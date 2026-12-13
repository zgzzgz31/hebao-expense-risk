package com.hebao.auth;

import com.hebao.admin.Department;
import com.hebao.admin.DepartmentRepository;
import com.hebao.common.ApiResponse;
import com.hebao.common.BusinessException;
import com.hebao.notify.NotificationRepository;
import com.hebao.notify.SseNotificationHub;
import com.hebao.user.AppUser;
import com.hebao.user.AppUserRepository;
import com.hebao.user.CurrentUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private static final String LOCK_PREFIX = "auth:login:lock:";
    private static final String FAIL_PREFIX = "auth:login:fail:";
    private static final int MAX_FAILURES = 5;
    private static final Duration LOCK_DURATION = Duration.ofMinutes(15);

    private final AuthenticationManager authenticationManager;
    private final AppUserRepository appUserRepository;
    private final DepartmentRepository departmentRepository;
    private final NotificationRepository notificationRepository;
    private final JwtService jwtService;
    private final CurrentUser currentUser;
    private final PasswordEncoder passwordEncoder;
    private final StringRedisTemplate redis;
    private final SseNotificationHub sseNotificationHub;

    public AuthController(
            AuthenticationManager authenticationManager,
            AppUserRepository appUserRepository,
            DepartmentRepository departmentRepository,
            NotificationRepository notificationRepository,
            JwtService jwtService,
            CurrentUser currentUser,
            PasswordEncoder passwordEncoder,
            StringRedisTemplate redis,
            SseNotificationHub sseNotificationHub
    ) {
        this.authenticationManager = authenticationManager;
        this.appUserRepository = appUserRepository;
        this.departmentRepository = departmentRepository;
        this.notificationRepository = notificationRepository;
        this.jwtService = jwtService;
        this.currentUser = currentUser;
        this.passwordEncoder = passwordEncoder;
        this.redis = redis;
        this.sseNotificationHub = sseNotificationHub;
    }

    @PostMapping("/login")
    public ApiResponse<LoginResponse> login(@Valid @RequestBody LoginRequest request, HttpServletRequest servletRequest) {
        String username = request.username().trim();
        String lockSubject = username + ":" + resolveClientIp(servletRequest);
        if (Boolean.TRUE.equals(redis.hasKey(LOCK_PREFIX + lockSubject))) {
            throw new BusinessException(429, "密码错误次数过多，当前终端已暂时锁定 15 分钟");
        }
        try {
            authenticationManager.authenticate(
                    new UsernamePasswordAuthenticationToken(username, request.password())
            );
        } catch (BadCredentialsException exception) {
            recordLoginFailure(lockSubject);
            throw exception;
        }
        clearLoginFailures(lockSubject);
        AppUser user = appUserRepository.findByUsername(username).orElseThrow();
        return ApiResponse.ok(buildLoginResponse(user));
    }

    @PostMapping("/refresh")
    public ApiResponse<LoginResponse> refresh(@Valid @RequestBody RefreshRequest request) {
        Long userId = jwtService.consumeRefreshToken(request.refreshToken());
        if (userId == null) {
            throw new BusinessException(401, "刷新令牌已失效，请重新登录");
        }
        AppUser user = appUserRepository.findById(userId)
                .filter(AppUser::isEnabled)
                .orElseThrow(() -> new BusinessException(401, "账号已停用或不存在，请重新登录"));
        return ApiResponse.ok(buildLoginResponse(user));
    }

    @PostMapping("/logout")
    public ApiResponse<Void> logout(
            @RequestBody(required = false) LogoutRequest body,
            HttpServletRequest request
    ) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header != null && header.startsWith("Bearer ")) {
            jwtService.blacklist(header.substring(7));
        }
        if (body != null && body.refreshToken() != null && !body.refreshToken().isBlank()) {
            jwtService.revokeRefreshToken(body.refreshToken());
        }
        return ApiResponse.ok(null);
    }

    private LoginResponse buildLoginResponse(AppUser user) {
        String deptName = departmentRepository.findById(user.getDepartmentId())
                .map(Department::getName)
                .orElse("");
        return new LoginResponse(
                jwtService.issue(user),
                jwtService.issueRefreshToken(user),
                user.getUsername(),
                user.getRole().name(),
                user.getDisplayName(),
                CurrentUser.canSubmit(user),
                user.getId(),
                deptName
        );
    }

    @GetMapping("/me")
    public ApiResponse<UserProfile> me() {
        AppUser user = currentUser.require();
        String deptName = departmentRepository.findById(user.getDepartmentId())
                .map(Department::getName)
                .orElse("");
        long unread = notificationRepository.countByUserIdAndReadFlagFalse(user.getId());
        return ApiResponse.ok(new UserProfile(
                user.getId(),
                user.getUsername(),
                user.getRole().name(),
                user.getDisplayName(),
                user.getDepartmentId(),
                deptName,
                CurrentUser.canSubmit(user),
                unread
        ));
    }

    @PostMapping("/change-password")
    @Transactional
    public ApiResponse<Void> changePassword(@Valid @RequestBody ChangePasswordRequest request) {
        AppUser user = currentUser.require();
        if (!passwordEncoder.matches(request.oldPassword(), user.getPasswordHash())) {
            throw new BusinessException(400, "原密码不正确");
        }
        if (request.oldPassword().equals(request.newPassword())) {
            throw new BusinessException(400, "新密码不能与原密码相同");
        }
        user.updatePassword(passwordEncoder.encode(request.newPassword()));
        user.incrementTokenVersion();
        appUserRepository.save(user);
        jwtService.syncUserAuthState(user);
        sseNotificationHub.disconnectUser(user.getId());
        return ApiResponse.ok(null);
    }

    private void recordLoginFailure(String lockSubject) {
        try {
            Long count = redis.opsForValue().increment(FAIL_PREFIX + lockSubject);
            if (count != null && count == 1L) {
                redis.expire(FAIL_PREFIX + lockSubject, LOCK_DURATION);
            }
            if (count != null && count >= MAX_FAILURES) {
                redis.opsForValue().set(LOCK_PREFIX + lockSubject, "1", LOCK_DURATION);
            }
        } catch (RuntimeException ignored) {
            // Redis 瞬时不可用时不阻塞正常认证异常返回
        }
    }

    private void clearLoginFailures(String lockSubject) {
        try {
            redis.delete(FAIL_PREFIX + lockSubject);
            redis.delete(LOCK_PREFIX + lockSubject);
        } catch (RuntimeException ignored) {
        }
    }

    private static String resolveClientIp(HttpServletRequest request) {
        if (request == null) {
            return "unknown";
        }
        String xff = request.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            return xff.split(",")[0].trim();
        }
        String realIp = request.getHeader("X-Real-IP");
        if (realIp != null && !realIp.isBlank()) {
            return realIp.trim();
        }
        String remote = request.getRemoteAddr();
        return (remote == null || remote.isBlank()) ? "unknown" : remote.trim();
    }

    public record LoginRequest(@NotBlank String username, @NotBlank String password) {
    }

    public record LoginResponse(
            String token,
            String refreshToken,
            String username,
            String role,
            String displayName,
            boolean canSubmit,
            Long id,
            String departmentName
    ) {
    }

    public record RefreshRequest(@NotBlank String refreshToken) {
    }

    public record LogoutRequest(String refreshToken) {
    }

    public record UserProfile(
            Long id,
            String username,
            String role,
            String displayName,
            Long departmentId,
            String departmentName,
            boolean canSubmit,
            long unreadNotifications
    ) {
    }

    public record ChangePasswordRequest(
            @NotBlank String oldPassword,
            @NotBlank @Size(min = 6, max = 64) String newPassword
    ) {
    }
}

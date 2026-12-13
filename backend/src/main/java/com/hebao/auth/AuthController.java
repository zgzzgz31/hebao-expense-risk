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
import java.util.Locale;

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
        String lockSubject = username.toLowerCase(Locale.ROOT) + ":" + resolveClientIp(servletRequest);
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
        JwtService.RotatedSession rotated = jwtService.rotateRefreshToken(request.refreshToken());
        if (rotated == null) {
            throw new BusinessException(401, "刷新令牌已失效，请重新登录");
        }
        return ApiResponse.ok(buildLoginResponse(rotated.user(), rotated.accessToken(), rotated.refreshToken()));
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
        return buildLoginResponse(user, jwtService.issue(user), jwtService.issueRefreshToken(user));
    }

    private LoginResponse buildLoginResponse(AppUser user, String accessToken, String refreshToken) {
        String deptName = departmentRepository.findById(user.getDepartmentId())
                .map(Department::getName)
                .orElse("");
        return new LoginResponse(
                accessToken,
                refreshToken,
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

    static String resolveClientIp(HttpServletRequest request) {
        if (request == null) {
            return "unknown";
        }
        String remote = request.getRemoteAddr();
        String normalizedRemote = (remote == null || remote.isBlank()) ? "unknown" : sanitizeIp(remote);
        // 仅当直连来源为受信任的回环或内网反向代理时，才解析转发头，防止公网直连伪造 X-Forwarded-For 绕过登录锁定
        if (!isTrustedProxy(normalizedRemote)) {
            return normalizedRemote;
        }
        String xff = request.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            String[] parts = xff.split(",");
            for (int i = parts.length - 1; i >= 0; i--) {
                String candidate = sanitizeIp(parts[i]);
                if (!candidate.isEmpty() && !isTrustedProxy(candidate)) {
                    return candidate;
                }
            }
            for (int i = parts.length - 1; i >= 0; i--) {
                String candidate = sanitizeIp(parts[i]);
                if (!candidate.isEmpty()) {
                    return candidate;
                }
            }
        }
        String realIp = request.getHeader("X-Real-IP");
        if (realIp != null && !realIp.isBlank()) {
            String candidate = sanitizeIp(realIp);
            if (!candidate.isEmpty()) {
                return candidate;
            }
        }
        return normalizedRemote;
    }

    private static boolean isTrustedProxy(String ip) {
        if (ip == null || ip.isBlank()) {
            return false;
        }
        if ("127.0.0.1".equals(ip) || "::1".equals(ip) || "0:0:0:0:0:0:0:1".equals(ip) || "localhost".equalsIgnoreCase(ip)) {
            return true;
        }
        if (ip.startsWith("10.") || ip.startsWith("192.168.")) {
            return true;
        }
        if (ip.startsWith("172.")) {
            String[] octets = ip.split("\\.");
            if (octets.length == 4) {
                try {
                    int second = Integer.parseInt(octets[1]);
                    return second >= 16 && second <= 31;
                } catch (NumberFormatException ignored) {
                }
            }
        }
        String lower = ip.toLowerCase(Locale.ROOT);
        return lower.startsWith("fc") || lower.startsWith("fd");
    }

    private static String sanitizeIp(String raw) {
        String trimmed = raw == null ? "" : raw.trim();
        if (trimmed.length() > 64) {
            trimmed = trimmed.substring(0, 64);
        }
        return trimmed.replaceAll("[^0-9a-fA-F.:_-]", "");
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

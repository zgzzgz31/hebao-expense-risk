package com.hebao.auth;

import com.hebao.config.JwtProperties;
import com.hebao.user.AppUser;
import com.hebao.user.AppUserRepository;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;

@Service
public class JwtService {

    private static final String BLACKLIST_PREFIX = "auth:blacklist:";
    private static final String REFRESH_PREFIX = "auth:refresh:";
    private static final String REFRESH_GRACE_PREFIX = "auth:refresh:grace:";
    private static final String USER_STATE_PREFIX = "auth:user_state:";
    private static final String SSE_TICKET_PREFIX = "sse:ticket:";
    private static final Duration REFRESH_TTL = Duration.ofDays(7);
    private static final Duration USER_STATE_TTL = Duration.ofMinutes(30);
    private static final Duration SSE_TICKET_TTL = Duration.ofSeconds(30);

    private final JwtProperties properties;
    private final StringRedisTemplate redis;
    private final AppUserRepository appUserRepository;

    public JwtService(JwtProperties properties, StringRedisTemplate redis, AppUserRepository appUserRepository) {
        this.properties = properties;
        this.redis = redis;
        this.appUserRepository = appUserRepository;
    }

    public String issue(AppUser user) {
        Instant now = Instant.now();
        Instant expiresAt = now.plusSeconds(properties.effectiveExpirationSeconds());
        syncUserAuthState(user);
        return Jwts.builder()
                .id(UUID.randomUUID().toString())
                .subject(user.getUsername())
                .claim("role", user.getRole().name())
                .claim("uid", user.getId())
                .claim("ver", user.getTokenVersion())
                .issuedAt(Date.from(now))
                .expiration(Date.from(expiresAt))
                .signWith(secretKey())
                .compact();
    }

    public Claims parse(String token) {
        return Jwts.parser()
                .verifyWith(secretKey())
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }

    public void blacklist(String token) {
        if (token == null || token.isBlank()) {
            return;
        }
        try {
            Claims claims = parse(token);
            String jti = claims.getId();
            Date expiration = claims.getExpiration();
            if (jti != null && expiration != null) {
                long remainSeconds = Math.max(1L, (expiration.getTime() - System.currentTimeMillis()) / 1000L);
                redis.opsForValue().set(BLACKLIST_PREFIX + jti, "1", Duration.ofSeconds(remainSeconds));
            }
        } catch (RuntimeException ignored) {
            // 已失效或格式错误的 token 无需再写入黑名单
        }
    }

    public boolean isBlacklisted(Claims claims) {
        String jti = claims.getId();
        if (jti == null || jti.isBlank()) {
            return false;
        }
        return Boolean.TRUE.equals(redis.hasKey(BLACKLIST_PREFIX + jti));
    }

    public boolean isTokenStateValid(Claims claims) {
        Number uidNum = claims.get("uid", Number.class);
        Number verNum = claims.get("ver", Number.class);
        int tokenVer = verNum == null ? 0 : verNum.intValue();
        if (uidNum == null) {
            return appUserRepository.findByUsername(claims.getSubject())
                    .map(u -> u.isEnabled() && u.getTokenVersion() == tokenVer)
                    .orElse(false);
        }
        Long uid = uidNum.longValue();
        String cached = null;
        try {
            cached = redis.opsForValue().get(USER_STATE_PREFIX + uid);
        } catch (RuntimeException ignored) {
        }
        if (cached != null && cached.contains(":")) {
            String[] parts = cached.split(":", 2);
            boolean enabled = "1".equals(parts[0]);
            int currentVer = Integer.parseInt(parts[1]);
            return enabled && currentVer == tokenVer;
        }
        AppUser user = appUserRepository.findById(uid).orElse(null);
        if (user == null) {
            return false;
        }
        syncUserAuthState(user);
        return user.isEnabled() && user.getTokenVersion() == tokenVer;
    }

    public void syncUserAuthState(AppUser user) {
        if (user == null || user.getId() == null) {
            return;
        }
        try {
            String state = (user.isEnabled() ? "1" : "0") + ":" + user.getTokenVersion();
            redis.opsForValue().set(USER_STATE_PREFIX + user.getId(), state, USER_STATE_TTL);
        } catch (RuntimeException ignored) {
        }
    }

    public String issueRefreshToken(AppUser user) {
        String token = (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", "");
        String payload = user.getId() + ":" + user.getTokenVersion();
        redis.opsForValue().set(REFRESH_PREFIX + token, payload, REFRESH_TTL);
        return token;
    }

    public Long consumeRefreshToken(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) {
            return null;
        }
        String value = redis.opsForValue().getAndDelete(REFRESH_PREFIX + refreshToken.trim());
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            String[] parts = value.trim().split(":", 2);
            Long uid = Long.parseLong(parts[0]);
            Integer tokenVer = parts.length > 1 ? Integer.parseInt(parts[1]) : null;
            AppUser user = appUserRepository.findById(uid).orElse(null);
            if (user == null || !user.isEnabled()) {
                return null;
            }
            if (tokenVer != null && user.getTokenVersion() != tokenVer) {
                return null;
            }
            return uid;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    public RotatedSession rotateRefreshToken(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) {
            return null;
        }
        String trimmed = refreshToken.trim();
        long graceSeconds = properties.effectiveRefreshGraceSeconds();
        if (graceSeconds > 0) {
            String gracePayload = redis.opsForValue().get(REFRESH_GRACE_PREFIX + trimmed);
            if (gracePayload != null && !gracePayload.isBlank()) {
                RotatedSession cached = parseGracePayload(gracePayload);
                if (cached != null) {
                    return cached;
                }
            }
        }

        Long userId = consumeRefreshToken(trimmed);
        if (userId == null) {
            return null;
        }
        AppUser user = appUserRepository.findById(userId)
                .filter(AppUser::isEnabled)
                .orElse(null);
        if (user == null) {
            return null;
        }
        String newAccessToken = issue(user);
        String newRefreshToken = issueRefreshToken(user);
        if (graceSeconds > 0) {
            String graceValue = user.getId() + "|" + user.getTokenVersion() + "|" + newRefreshToken + "|" + newAccessToken;
            try {
                redis.opsForValue().set(REFRESH_GRACE_PREFIX + trimmed, graceValue, Duration.ofSeconds(graceSeconds));
            } catch (RuntimeException ignored) {
            }
        }
        return new RotatedSession(user, newAccessToken, newRefreshToken);
    }

    private RotatedSession parseGracePayload(String payload) {
        String[] parts = payload.split("\\|", 4);
        if (parts.length != 4) {
            return null;
        }
        try {
            Long uid = Long.parseLong(parts[0]);
            int tokenVer = Integer.parseInt(parts[1]);
            String newRefreshToken = parts[2];
            String newAccessToken = parts[3];
            // 仅当新刷新令牌仍存活且账号未停用/未递增 tokenVersion 时允许宽限窗口幂等返回
            if (!Boolean.TRUE.equals(redis.hasKey(REFRESH_PREFIX + newRefreshToken))) {
                return null;
            }
            AppUser user = appUserRepository.findById(uid)
                    .filter(u -> u.isEnabled() && u.getTokenVersion() == tokenVer)
                    .orElse(null);
            if (user == null) {
                return null;
            }
            return new RotatedSession(user, newAccessToken, newRefreshToken);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    public void revokeRefreshToken(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) {
            return;
        }
        String trimmed = refreshToken.trim();
        try {
            redis.delete(REFRESH_PREFIX + trimmed);
            redis.delete(REFRESH_GRACE_PREFIX + trimmed);
        } catch (RuntimeException ignored) {
        }
    }

    public record RotatedSession(AppUser user, String accessToken, String refreshToken) {
    }

    public String issueSseTicket(AppUser user) {
        String ticket = (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", "");
        redis.opsForValue().set(SSE_TICKET_PREFIX + ticket, user.getId() + ":" + user.getTokenVersion(), SSE_TICKET_TTL);
        return ticket;
    }

    public AppUser consumeSseTicket(String ticket) {
        if (ticket == null || ticket.isBlank()) {
            return null;
        }
        String value = redis.opsForValue().getAndDelete(SSE_TICKET_PREFIX + ticket.trim());
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            String[] parts = value.trim().split(":", 2);
            Long uid = Long.parseLong(parts[0]);
            int ver = parts.length > 1 ? Integer.parseInt(parts[1]) : 0;
            return appUserRepository.findById(uid)
                    .filter(u -> u.isEnabled() && u.getTokenVersion() == ver)
                    .orElse(null);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private SecretKey secretKey() {
        return Keys.hmacShaKeyFor(properties.secret().getBytes(StandardCharsets.UTF_8));
    }
}

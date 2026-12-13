package com.hebao.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "hebao.jwt")
public record JwtProperties(
        String secret,
        Integer expirationMinutes,
        Integer expirationHours,
        Integer refreshGraceSeconds
) {

    public long effectiveExpirationSeconds() {
        if (expirationMinutes != null && expirationMinutes > 0) {
            return expirationMinutes * 60L;
        }
        int hours = (expirationHours != null && expirationHours > 0) ? expirationHours : 12;
        return hours * 3600L;
    }

    public long effectiveRefreshGraceSeconds() {
        if (refreshGraceSeconds == null) {
            return 8L;
        }
        return Math.max(0L, Math.min(30L, refreshGraceSeconds));
    }
}

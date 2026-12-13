package com.hebao.common;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

/**
 * 基于 Redis ZSET + Lua 原子脚本的真滑动时间窗限流器（消除固定窗口临界双倍突发流量漏洞）。
 */
@Service
public class RedisRateLimiter {

    private static final DefaultRedisScript<Long> SLIDING_WINDOW_SCRIPT = new DefaultRedisScript<>(
            """
            local key = KEYS[1]
            local now = tonumber(ARGV[1])
            local windowMs = tonumber(ARGV[2])
            local maxRequests = tonumber(ARGV[3])
            local member = ARGV[4]
            local minScore = now - windowMs

            redis.call('ZREMRANGEBYSCORE', key, '-inf', minScore)
            local current = redis.call('ZCARD', key)
            if current >= maxRequests then
                return 0
            end
            redis.call('ZADD', key, now, member)
            redis.call('PEXPIRE', key, windowMs)
            return 1
            """,
            Long.class
    );

    private final StringRedisTemplate redis;

    public RedisRateLimiter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public void checkLimit(String key, int maxRequests, int windowSeconds) {
        checkLimitAt(key, maxRequests, windowSeconds * 1000L, System.currentTimeMillis());
    }

    public void checkLimitAt(String key, int maxRequests, long windowMs, long nowEpochMs) {
        String member = nowEpochMs + ":" + UUID.randomUUID();
        Long allowed = redis.execute(
                SLIDING_WINDOW_SCRIPT,
                List.of(key),
                String.valueOf(nowEpochMs),
                String.valueOf(Math.max(1L, windowMs)),
                String.valueOf(maxRequests),
                member
        );
        if (allowed != null && allowed == 0L) {
            throw new BusinessException(429, "操作过于频繁，请稍后再试");
        }
    }
}

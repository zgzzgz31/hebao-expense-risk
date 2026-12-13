package com.hebao.common;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * 基于 Redis SET NX EX + Lua 原子释放的分布式锁服务。
 */
@Service
public class RedisLockService {

    private static final DefaultRedisScript<Long> UNLOCK_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class
    );

    private final StringRedisTemplate redis;

    public RedisLockService(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public String tryLock(String key, Duration ttl) {
        String token = UUID.randomUUID().toString();
        Boolean acquired = redis.opsForValue().setIfAbsent(key, token, ttl);
        return Boolean.TRUE.equals(acquired) ? token : null;
    }

    public void unlock(String key, String token) {
        if (token == null) {
            return;
        }
        redis.execute(UNLOCK_SCRIPT, List.of(key), token);
    }

    public boolean executeWithLock(String key, Duration ttl, Runnable action) {
        String token = tryLock(key, ttl);
        if (token == null) {
            return false;
        }
        try {
            action.run();
            return true;
        } finally {
            unlock(key, token);
        }
    }

    public <T> T executeWithLock(String key, Duration ttl, Supplier<T> supplier, Supplier<T> onLockBusy) {
        String token = tryLock(key, ttl);
        if (token == null) {
            return onLockBusy.get();
        }
        try {
            return supplier.get();
        } finally {
            unlock(key, token);
        }
    }
}

package com.hebao.claim;

import com.hebao.common.BusinessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 基于 Redis Lua 原子脚本的当日 6 位序列单号服务（BX + yyyyMMdd + 6位序列，共16位）；
 * 键缺失时原子回填 MySQL 存量最大序号并统一设置 48h 过期时间，免疫 Redis 重启或并发初始化竞态。
 */
@Service
public class ClaimNumberService {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter DAY = DateTimeFormatter.BASIC_ISO_DATE;
    private static final long TTL_SECONDS = 48 * 3600L;
    private static final long MAX_DAILY_SEQUENCE = 999_999L;

    private static final DefaultRedisScript<Long> INCR_IF_EXISTS_SCRIPT = new DefaultRedisScript<>(
            """
            if redis.call('EXISTS', KEYS[1]) == 0 then
                return -1
            end
            local seq = redis.call('INCR', KEYS[1])
            if redis.call('TTL', KEYS[1]) < 0 then
                redis.call('EXPIRE', KEYS[1], tonumber(ARGV[1]))
            end
            return seq
            """,
            Long.class
    );

    private static final DefaultRedisScript<Long> INIT_AND_INCR_SCRIPT = new DefaultRedisScript<>(
            """
            if redis.call('EXISTS', KEYS[1]) == 0 then
                redis.call('SET', KEYS[1], ARGV[1], 'EX', tonumber(ARGV[2]))
            end
            local seq = redis.call('INCR', KEYS[1])
            if redis.call('TTL', KEYS[1]) < 0 then
                redis.call('EXPIRE', KEYS[1], tonumber(ARGV[2]))
            end
            return seq
            """,
            Long.class
    );

    private final StringRedisTemplate redis;
    private final ExpenseClaimRepository expenseClaimRepository;

    public ClaimNumberService(StringRedisTemplate redis, ExpenseClaimRepository expenseClaimRepository) {
        this.redis = redis;
        this.expenseClaimRepository = expenseClaimRepository;
    }

    public String next() {
        LocalDate today = LocalDate.now(SHANGHAI);
        String dayStr = today.format(DAY);
        String key = "claim:no:" + dayStr;
        String prefix = "BX" + dayStr;

        Long sequence = redis.execute(INCR_IF_EXISTS_SCRIPT, List.of(key), String.valueOf(TTL_SECONDS));
        if (sequence == null || sequence < 0) {
            long maxExisting = resolveMaxSequenceFromDb(prefix);
            sequence = redis.execute(
                    INIT_AND_INCR_SCRIPT,
                    List.of(key),
                    String.valueOf(maxExisting),
                    String.valueOf(TTL_SECONDS)
            );
        }
        if (sequence == null || sequence <= 0) {
            throw new BusinessException(500, "生成报销单号失败");
        }
        if (sequence > MAX_DAILY_SEQUENCE) {
            throw new BusinessException(400, "当日报销单数量已达上限");
        }
        return prefix + String.format("%06d", sequence);
    }

    private long resolveMaxSequenceFromDb(String prefix) {
        Long maxSeq = expenseClaimRepository.findMaxClaimSequenceByPrefix(prefix);
        return maxSeq == null ? 0L : Math.max(0L, maxSeq);
    }
}

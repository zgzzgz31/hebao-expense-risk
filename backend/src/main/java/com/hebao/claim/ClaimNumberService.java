package com.hebao.claim;

import com.hebao.common.BusinessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

@Service
public class ClaimNumberService {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter DAY = DateTimeFormatter.BASIC_ISO_DATE;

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

        if (!Boolean.TRUE.equals(redis.hasKey(key))) {
            int maxExisting = resolveMaxSequenceFromDb(prefix);
            redis.opsForValue().setIfAbsent(key, String.valueOf(maxExisting), Duration.ofHours(48));
        }

        Long sequence = redis.opsForValue().increment(key);
        if (sequence == null) {
            throw new BusinessException(500, "生成报销单号失败");
        }
        if (sequence == 1L) {
            redis.expire(key, Duration.ofHours(48));
        }
        if (sequence > 9999) {
            throw new BusinessException(400, "当日报销单数量已达上限");
        }
        return prefix + String.format("%04d", sequence);
    }

    private int resolveMaxSequenceFromDb(String prefix) {
        String maxClaimNo = expenseClaimRepository.findMaxClaimNoByPrefix(prefix);
        if (maxClaimNo == null || maxClaimNo.length() <= prefix.length()) {
            return 0;
        }
        try {
            return Integer.parseInt(maxClaimNo.substring(prefix.length()));
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }
}

package com.hebao.recognition;

import com.hebao.claim.ClaimMessage;
import com.hebao.common.TraceIdFilter;
import com.hebao.config.RabbitConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

@Component
public class RecognitionListener {

    private static final Logger log = LoggerFactory.getLogger(RecognitionListener.class);
    public static final String CONSUMED_PREFIX = "mq:consumed:";

    private static final DefaultRedisScript<Long> TRY_ACQUIRE_SCRIPT = new DefaultRedisScript<>(
            """
            local current = redis.call('GET', KEYS[1])
            if current == 'DONE' or current == 'PROCESSING' then
                return 0
            end
            redis.call('SET', KEYS[1], 'PROCESSING', 'EX', tonumber(ARGV[1]))
            return 1
            """,
            Long.class
    );

    private static final DefaultRedisScript<Long> RELEASE_PROCESSING_SCRIPT = new DefaultRedisScript<>(
            """
            if redis.call('GET', KEYS[1]) == 'PROCESSING' then
                return redis.call('DEL', KEYS[1])
            end
            return 0
            """,
            Long.class
    );

    private final RecognitionService recognitionService;
    private final StringRedisTemplate redis;

    public RecognitionListener(RecognitionService recognitionService, StringRedisTemplate redis) {
        this.recognitionService = recognitionService;
        this.redis = redis;
    }

    @RabbitListener(queues = RabbitConfig.RECOGNIZE, containerFactory = "hebaoListenerContainerFactory")
    public void onRecognize(ClaimMessage message) {
        withTraceAndIdempotency(message, () -> {
            log.info("开始识票 claimId={} event={}", message.claimId(), message.event());
            recognitionService.recognize(message.claimId());
        });
    }

    @RabbitListener(queues = RabbitConfig.RECOGNIZE_TIMEOUT, containerFactory = "hebaoListenerContainerFactory")
    public void onTimeout(ClaimMessage message) {
        withTraceAndIdempotency(message, () -> recognitionService.timeout(message.claimId(), message.createdAt()));
    }

    @RabbitListener(queues = RabbitConfig.FINANCE_REMIND, containerFactory = "hebaoListenerContainerFactory")
    public void onFinanceRemind(ClaimMessage message) {
        withTraceAndIdempotency(message, () -> recognitionService.remindFinance(message.claimId()));
    }

    private void withTraceAndIdempotency(ClaimMessage message, Runnable action) {
        if (message == null || message.claimId() == null) {
            return;
        }
        if (message.traceId() != null && !message.traceId().isBlank()) {
            MDC.put(TraceIdFilter.MDC_KEY, message.traceId());
        }
        String key = (message.messageId() != null && !message.messageId().isBlank())
                ? CONSUMED_PREFIX + message.messageId()
                : null;
        try {
            if (key != null) {
                Long acquired = redis.execute(TRY_ACQUIRE_SCRIPT, List.of(key), "180");
                if (acquired != null && acquired == 0L) {
                    log.info("跳过重复或处理中消息 messageId={} claimId={}", message.messageId(), message.claimId());
                    return;
                }
            }
            action.run();
            if (key != null) {
                redis.opsForValue().set(key, "DONE", Duration.ofHours(24));
            }
        } catch (RuntimeException exception) {
            if (key != null) {
                try {
                    redis.execute(RELEASE_PROCESSING_SCRIPT, List.of(key));
                } catch (RuntimeException ignored) {
                }
            }
            throw exception;
        } finally {
            MDC.remove(TraceIdFilter.MDC_KEY);
        }
    }
}

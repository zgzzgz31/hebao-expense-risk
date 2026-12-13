package com.hebao.outbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hebao.claim.ClaimMessage;
import com.hebao.common.BusinessException;
import com.hebao.common.RedisLockService;
import com.hebao.common.TraceIdFilter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 本地消息表（Transactional Outbox）乐观抢占投递 + Publisher Confirm 确认闭环与定时补偿服务。
 */
@Service
public class OutboxRelayService {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelayService.class);
    private static final int MAX_RETRIES = 10;
    private static final Duration SENDING_LEASE = Duration.ofSeconds(60);

    private final OutboxEventRepository outboxEventRepository;
    private final RabbitTemplate rabbitTemplate;
    private final ObjectMapper objectMapper;
    private final RedisLockService redisLockService;
    private final TransactionTemplate newTxTemplate;

    public OutboxRelayService(
            OutboxEventRepository outboxEventRepository,
            RabbitTemplate rabbitTemplate,
            ObjectMapper objectMapper,
            RedisLockService redisLockService,
            PlatformTransactionManager transactionManager
    ) {
        this.outboxEventRepository = outboxEventRepository;
        this.rabbitTemplate = rabbitTemplate;
        this.objectMapper = objectMapper;
        this.redisLockService = redisLockService;
        this.newTxTemplate = new TransactionTemplate(transactionManager);
        this.newTxTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public void enqueue(
            String aggregateType,
            Long aggregateId,
            String exchangeName,
            String routingKey,
            ClaimMessage message
    ) {
        try {
            String json = objectMapper.writeValueAsString(message);
            OutboxEvent saved = outboxEventRepository.save(OutboxEvent.pending(
                    message.messageId(),
                    aggregateType,
                    aggregateId,
                    exchangeName,
                    routingKey,
                    json,
                    MDC.get(TraceIdFilter.MDC_KEY)
            ));
            Long eventId = saved.getId();
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        dispatchSingle(eventId);
                    }
                });
            } else {
                dispatchSingle(eventId);
            }
        } catch (Exception exception) {
            throw new IllegalStateException("写入本地消息表失败", exception);
        }
    }

    @Scheduled(fixedDelay = 5000)
    public void relayPending() {
        redisLockService.executeWithLock("lock:job:outbox-relay", Duration.ofSeconds(30), () -> {
            List<OutboxEvent> candidates = outboxEventRepository.findRelayCandidates(
                    Instant.now(),
                    PageRequest.of(0, 50)
            );
            for (OutboxEvent event : candidates) {
                dispatchSingle(event.getId());
            }
        });
    }

    public void dispatchSingle(Long outboxId) {
        OutboxEvent claimedEvent = newTxTemplate.execute(status -> {
            Instant now = Instant.now();
            int claimed = outboxEventRepository.claimForSending(outboxId, now, now.plus(SENDING_LEASE));
            if (claimed != 1) {
                return null;
            }
            return outboxEventRepository.findById(outboxId).orElse(null);
        });
        if (claimedEvent == null) {
            return;
        }

        String failureReason = null;
        try {
            ClaimMessage message = objectMapper.readValue(claimedEvent.getPayload(), ClaimMessage.class);
            CorrelationData correlation = new CorrelationData(claimedEvent.getEventId());
            rabbitTemplate.convertAndSend(
                    claimedEvent.getExchangeName(),
                    claimedEvent.getRoutingKey(),
                    message,
                    correlation
            );
            if (isCorrelatedConfirmEnabled()) {
                CorrelationData.Confirm confirm = correlation.getFuture().get(5, TimeUnit.SECONDS);
                if (confirm != null && !confirm.isAck()) {
                    throw new IllegalStateException("Broker NACK: " + confirm.getReason());
                }
                if (correlation.getReturned() != null) {
                    throw new IllegalStateException("Broker Returned unroutable: " + correlation.getReturned().getReplyText());
                }
            }
        } catch (Exception exception) {
            failureReason = exception.getMessage() == null ? exception.getClass().getSimpleName() : exception.getMessage();
            log.warn("Outbox 投递 RabbitMQ 失败 id={} routingKey={}: {}",
                    outboxId, claimedEvent.getRoutingKey(), failureReason);
        }

        final String finalFailure = failureReason;
        newTxTemplate.executeWithoutResult(status -> {
            OutboxEvent current = outboxEventRepository.findById(outboxId).orElse(null);
            if (current == null) {
                return;
            }
            if (finalFailure == null) {
                current.markSent();
            } else {
                current.markRetry(finalFailure, MAX_RETRIES);
            }
            outboxEventRepository.save(current);
        });
    }

    private boolean isCorrelatedConfirmEnabled() {
        ConnectionFactory cf = rabbitTemplate.getConnectionFactory();
        if (cf instanceof CachingConnectionFactory caching) {
            return caching.isPublisherConfirms();
        }
        return false;
    }

    public List<OutboxEvent> listRecent() {
        return outboxEventRepository.findTop50ByOrderByIdDesc();
    }

    public void retryEvent(Long id) {
        newTxTemplate.executeWithoutResult(status -> {
            OutboxEvent event = outboxEventRepository.findById(id)
                    .orElseThrow(() -> new BusinessException(404, "Outbox 事件不存在"));
            event.resetForManualRetry();
            outboxEventRepository.save(event);
        });
        dispatchSingle(id);
    }
}

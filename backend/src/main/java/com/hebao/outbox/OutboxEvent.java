package com.hebao.outbox;

import com.hebao.common.BusinessException;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

@Entity
@Table(name = "outbox_event")
public class OutboxEvent {

    public static final String PENDING = "PENDING";
    public static final String SENDING = "SENDING";
    public static final String SENT = "SENT";
    public static final String FAILED = "FAILED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "event_id", nullable = false, unique = true, length = 64)
    private String eventId;

    @Column(name = "aggregate_type", nullable = false, length = 32)
    private String aggregateType;

    @Column(name = "aggregate_id", nullable = false)
    private Long aggregateId;

    @Column(name = "exchange_name", nullable = false, length = 64)
    private String exchangeName;

    @Column(name = "routing_key", nullable = false, length = 64)
    private String routingKey;

    @Column(nullable = false, columnDefinition = "text")
    private String payload;

    @Column(name = "trace_id", length = 32)
    private String traceId;

    @Column(nullable = false, length = 16)
    private String status;

    @Column(name = "retry_count", nullable = false)
    private int retryCount;

    @Column(name = "next_retry_at", nullable = false)
    private Instant nextRetryAt;

    @Column(name = "last_error", length = 255)
    private String lastError;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "sent_at")
    private Instant sentAt;

    public static OutboxEvent pending(
            String eventId,
            String aggregateType,
            Long aggregateId,
            String exchangeName,
            String routingKey,
            String payload,
            String traceId
    ) {
        Instant now = Instant.now();
        OutboxEvent event = new OutboxEvent();
        event.eventId = eventId;
        event.aggregateType = aggregateType;
        event.aggregateId = aggregateId;
        event.exchangeName = exchangeName;
        event.routingKey = routingKey;
        event.payload = payload;
        event.traceId = traceId;
        event.status = PENDING;
        event.retryCount = 0;
        event.nextRetryAt = now;
        event.createdAt = now;
        return event;
    }

    public void markSent() {
        this.status = SENT;
        this.sentAt = Instant.now();
        this.lastError = null;
    }

    public void markRetry(String error, int maxRetries) {
        this.retryCount += 1;
        this.lastError = error == null ? null : (error.length() > 250 ? error.substring(0, 250) : error);
        if (this.retryCount >= maxRetries) {
            this.status = FAILED;
        } else {
            this.status = PENDING;
            long delaySec = Math.min(300L, 5L * (1L << Math.min(6, this.retryCount - 1)));
            this.nextRetryAt = Instant.now().plus(delaySec, ChronoUnit.SECONDS);
        }
    }

    public void resetForManualRetry() {
        if (SENT.equals(this.status)) {
            throw new BusinessException(409, "已成功投递的事件不允许重复重投");
        }
        this.status = PENDING;
        this.retryCount = 0;
        this.lastError = null;
        this.nextRetryAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public String getEventId() {
        return eventId;
    }

    public String getAggregateType() {
        return aggregateType;
    }

    public Long getAggregateId() {
        return aggregateId;
    }

    public String getExchangeName() {
        return exchangeName;
    }

    public String getRoutingKey() {
        return routingKey;
    }

    public String getPayload() {
        return payload;
    }

    public String getTraceId() {
        return traceId;
    }

    public String getStatus() {
        return status;
    }

    public int getRetryCount() {
        return retryCount;
    }

    public Instant getNextRetryAt() {
        return nextRetryAt;
    }

    public String getLastError() {
        return lastError;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getSentAt() {
        return sentAt;
    }
}

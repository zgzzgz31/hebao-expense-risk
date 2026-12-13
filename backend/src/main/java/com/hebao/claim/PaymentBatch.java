package com.hebao.claim;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;

@Entity
@Table(name = "payment_batch")
public class PaymentBatch {

    public static final String PENDING = "PENDING";
    public static final String COMPLETED = "COMPLETED";
    public static final String FAILED = "FAILED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "batch_no", nullable = false, length = 32)
    private String batchNo;

    @Column(name = "operator_id", nullable = false)
    private Long operatorId;

    @Column(nullable = false, length = 32)
    private String channel;

    @Column(name = "claim_count", nullable = false)
    private int claimCount;

    @Column(name = "total_amount", nullable = false, precision = 14, scale = 2)
    private BigDecimal totalAmount;

    @Column(nullable = false, length = 16)
    private String status;

    @Column(name = "bank_ref", length = 64)
    private String bankRef;

    @Column(length = 255)
    private String remark;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    public static PaymentBatch create(
            String batchNo,
            Long operatorId,
            String channel,
            int claimCount,
            BigDecimal totalAmount,
            String bankRef,
            String remark
    ) {
        PaymentBatch batch = new PaymentBatch();
        batch.batchNo = batchNo;
        batch.operatorId = operatorId;
        batch.channel = channel == null || channel.isBlank() ? "CORPORATE_BANK" : channel.trim().toUpperCase();
        batch.claimCount = claimCount;
        batch.totalAmount = totalAmount;
        batch.status = PENDING;
        batch.bankRef = bankRef;
        batch.remark = remark;
        batch.createdAt = Instant.now();
        return batch;
    }

    public void markCompleted(String bankRef, String remark) {
        this.status = COMPLETED;
        if (bankRef != null && !bankRef.isBlank()) {
            this.bankRef = bankRef.trim();
        }
        if (remark != null && !remark.isBlank()) {
            this.remark = remark.trim();
        }
        this.completedAt = Instant.now();
    }

    public void markFailed(String reason) {
        this.status = FAILED;
        this.remark = reason != null && reason.length() > 250 ? reason.substring(0, 250) : reason;
    }

    public Long getId() {
        return id;
    }

    public String getBatchNo() {
        return batchNo;
    }

    public Long getOperatorId() {
        return operatorId;
    }

    public String getChannel() {
        return channel;
    }

    public int getClaimCount() {
        return claimCount;
    }

    public BigDecimal getTotalAmount() {
        return totalAmount;
    }

    public String getStatus() {
        return status;
    }

    public String getBankRef() {
        return bankRef;
    }

    public String getRemark() {
        return remark;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getCompletedAt() {
        return completedAt;
    }
}

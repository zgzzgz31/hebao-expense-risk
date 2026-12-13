package com.hebao.claim;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "operation_log")
public class OperationLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "claim_id", nullable = false)
    private Long claimId;

    @Column(name = "operator_id")
    private Long operatorId;

    @Column(nullable = false, length = 32)
    private String action;

    @Column(length = 255)
    private String detail;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    public static OperationLog of(Long claimId, Long operatorId, String action, String detail) {
        OperationLog log = new OperationLog();
        log.claimId = claimId;
        log.operatorId = operatorId;
        log.action = action;
        log.detail = detail;
        log.createdAt = Instant.now();
        return log;
    }

    public static OperationLog submit(Long claimId, Long operatorId) {
        return of(claimId, operatorId, "SUBMIT", null);
    }

    public String getAction() {
        return action;
    }

    public String getDetail() {
        return detail;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Long getOperatorId() {
        return operatorId;
    }
}

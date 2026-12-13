package com.hebao.claim;

import com.hebao.risk.RiskLevel;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "risk_hit")
public class RiskHitRecord {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "claim_id", nullable = false)
    private Long claimId;

    @Column(name = "invoice_id")
    private Long invoiceId;

    @Column(name = "rule_code", nullable = false, length = 16)
    private String ruleCode;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private RiskLevel level;

    @Column(nullable = false, length = 255)
    private String message;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    public static RiskHitRecord create(Long claimId, Long invoiceId, String ruleCode, RiskLevel level, String message) {
        RiskHitRecord hit = new RiskHitRecord();
        hit.claimId = claimId;
        hit.invoiceId = invoiceId;
        String safeCode = ruleCode == null ? "UNKNOWN" : ruleCode.trim();
        hit.ruleCode = safeCode.length() > 16 ? safeCode.substring(0, 16) : safeCode;
        hit.level = level;
        String safeMsg = message == null ? "" : message.trim();
        hit.message = safeMsg.length() > 250 ? safeMsg.substring(0, 250) : safeMsg;
        hit.createdAt = Instant.now();
        return hit;
    }

    public Long getClaimId() {
        return claimId;
    }

    public String getRuleCode() {
        return ruleCode;
    }

    public RiskLevel getLevel() {
        return level;
    }

    public String getMessage() {
        return message;
    }
}

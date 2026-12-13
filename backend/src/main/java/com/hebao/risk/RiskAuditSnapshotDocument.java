package com.hebao.risk;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.mapping.Document;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@Document("risk_audit_snapshot")
@CompoundIndex(name = "idx_risk_claim_created", def = "{'claimId': 1, 'createdAt': -1}")
public class RiskAuditSnapshotDocument {

    @Id
    private String id;
    private Long claimId;
    private String claimNo;
    private String trigger;
    private String traceId;
    private long durationMs;
    private String finalLevel;
    private int riskScore;
    private Map<String, Object> ruleConfigsSnapshot;
    private List<InvoiceFactSnapshot> invoiceFactsSnapshot;
    private List<HitSnapshot> hits;
    private Map<String, Long> ruleDurationsMs;
    private Instant createdAt;

    public static RiskAuditSnapshotDocument create(
            Long claimId,
            String claimNo,
            String trigger,
            String traceId,
            long durationMs,
            String finalLevel,
            int riskScore,
            Map<String, Object> ruleConfigsSnapshot,
            List<InvoiceFactSnapshot> invoiceFactsSnapshot,
            List<HitSnapshot> hits,
            Map<String, Long> ruleDurationsMs
    ) {
        RiskAuditSnapshotDocument doc = new RiskAuditSnapshotDocument();
        doc.claimId = claimId;
        doc.claimNo = claimNo;
        doc.trigger = trigger;
        doc.traceId = traceId;
        doc.durationMs = durationMs;
        doc.finalLevel = finalLevel;
        doc.riskScore = riskScore;
        doc.ruleConfigsSnapshot = ruleConfigsSnapshot;
        doc.invoiceFactsSnapshot = invoiceFactsSnapshot;
        doc.hits = hits;
        doc.ruleDurationsMs = ruleDurationsMs;
        doc.createdAt = Instant.now();
        return doc;
    }

    public RiskAuditSnapshotDocument maskedCopy(
            Map<String, Object> maskedRuleConfigs,
            List<InvoiceFactSnapshot> maskedFacts,
            List<HitSnapshot> maskedHits
    ) {
        RiskAuditSnapshotDocument copy = new RiskAuditSnapshotDocument();
        copy.id = this.id;
        copy.claimId = this.claimId;
        copy.claimNo = this.claimNo;
        copy.trigger = this.trigger;
        copy.traceId = this.traceId;
        copy.durationMs = this.durationMs;
        copy.finalLevel = this.finalLevel;
        copy.riskScore = this.riskScore;
        copy.ruleConfigsSnapshot = maskedRuleConfigs;
        copy.invoiceFactsSnapshot = maskedFacts;
        copy.hits = maskedHits;
        copy.ruleDurationsMs = this.ruleDurationsMs;
        copy.createdAt = this.createdAt;
        return copy;
    }

    public String getId() {
        return id;
    }

    public Long getClaimId() {
        return claimId;
    }

    public String getClaimNo() {
        return claimNo;
    }

    public String getTrigger() {
        return trigger;
    }

    public String getTraceId() {
        return traceId;
    }

    public long getDurationMs() {
        return durationMs;
    }

    public String getFinalLevel() {
        return finalLevel;
    }

    public int getRiskScore() {
        return riskScore;
    }

    public Map<String, Object> getRuleConfigsSnapshot() {
        return ruleConfigsSnapshot;
    }

    public List<InvoiceFactSnapshot> getInvoiceFactsSnapshot() {
        return invoiceFactsSnapshot;
    }

    public List<HitSnapshot> getHits() {
        return hits;
    }

    public Map<String, Long> getRuleDurationsMs() {
        return ruleDurationsMs;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public record InvoiceFactSnapshot(
            Long invoiceId,
            String normalizedNo,
            String invoiceNumber,
            LocalDate invoiceDate,
            String sellerTaxNo,
            String buyerName,
            String buyerTaxNo,
            BigDecimal amount,
            BigDecimal tax,
            BigDecimal total
    ) {
    }

    public record HitSnapshot(String code, String level, String message, Long invoiceId) {
    }
}

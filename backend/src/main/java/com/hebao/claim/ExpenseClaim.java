package com.hebao.claim;

import com.hebao.common.BusinessException;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;

@Entity
@Table(name = "expense_claim")
public class ExpenseClaim {

    public static final String RECOGNIZING = "RECOGNIZING";
    public static final String PENDING_FINANCE = "PENDING_FINANCE";
    public static final String PENDING_MANAGER = "PENDING_MANAGER";
    public static final String REJECTED = "REJECTED";
    public static final String APPROVED = "APPROVED";
    public static final String PAID = "PAID";
    public static final String CANCELLED = "CANCELLED";

    public static final String BUDGET_NONE = "NONE";
    public static final String BUDGET_FROZEN = "FROZEN";
    public static final String BUDGET_CONSUMED = "CONSUMED";
    public static final String BUDGET_RELEASED = "RELEASED";

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Version
    @Column(nullable = false)
    private Long version;

    @Column(name = "claim_no", nullable = false, length = 16)
    private String claimNo;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "expense_type_id", nullable = false)
    private Long expenseTypeId;

    @Column(nullable = false, length = 200)
    private String reason;

    @Column(name = "claim_amount", nullable = false, precision = 12, scale = 2)
    private BigDecimal claimAmount;

    @Column(nullable = false, length = 32)
    private String status;

    @Column(name = "risk_score", nullable = false)
    private int riskScore;

    @Column(name = "highest_risk_level", length = 16)
    private String highestRiskLevel;

    @Column(name = "current_approver_id")
    private Long currentApproverId;

    @JdbcTypeCode(SqlTypes.TINYINT)
    @Column(name = "approval_stage", nullable = false)
    private int approvalStage;

    @Column(name = "idempotency_key", length = 64)
    private String idempotencyKey;

    @Column(name = "reject_reason")
    private String rejectReason;

    @Column(name = "paid_by")
    private Long paidBy;

    @Column(name = "paid_at")
    private Instant paidAt;

    @Column(name = "payment_ref", length = 64)
    private String paymentRef;

    @Column(name = "payment_batch_id")
    private Long paymentBatchId;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "budget_month", columnDefinition = "char(7)", length = 7)
    private String budgetMonth;

    @Column(name = "budget_state", nullable = false, length = 16)
    private String budgetState;

    @Column(name = "voucher_object_key", length = 255)
    private String voucherObjectKey;

    @Column(name = "semantic_summary", length = 255)
    private String semanticSummary;

    @Column(name = "submitted_at", nullable = false)
    private Instant submittedAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public static ExpenseClaim create(String claimNo, Long userId, Long expenseTypeId, String reason, BigDecimal claimAmount) {
        return create(claimNo, userId, expenseTypeId, reason, claimAmount, null);
    }

    public static ExpenseClaim create(
            String claimNo,
            Long userId,
            Long expenseTypeId,
            String reason,
            BigDecimal claimAmount,
            String idempotencyKey
    ) {
        Instant now = Instant.now();
        ExpenseClaim claim = new ExpenseClaim();
        claim.claimNo = claimNo;
        claim.userId = userId;
        claim.expenseTypeId = expenseTypeId;
        claim.reason = reason;
        claim.claimAmount = claimAmount;
        claim.status = RECOGNIZING;
        claim.riskScore = 0;
        claim.approvalStage = 0;
        claim.idempotencyKey = (idempotencyKey == null || idempotencyKey.isBlank()) ? null : idempotencyKey.trim();
        claim.budgetMonth = YearMonth.now(SHANGHAI).toString();
        claim.budgetState = BUDGET_NONE;
        claim.submittedAt = now;
        claim.updatedAt = now;
        return claim;
    }

    public Long getId() {
        return id;
    }

    public Long getVersion() {
        return version;
    }

    public String getClaimNo() {
        return claimNo;
    }

    public Long getUserId() {
        return userId;
    }

    public Long getExpenseTypeId() {
        return expenseTypeId;
    }

    public String getReason() {
        return reason;
    }

    public BigDecimal getClaimAmount() {
        return claimAmount;
    }

    public String getStatus() {
        return status;
    }

    public int getRiskScore() {
        return riskScore;
    }

    public String getHighestRiskLevel() {
        return highestRiskLevel;
    }

    public Long getCurrentApproverId() {
        return currentApproverId;
    }

    public int getApprovalStage() {
        return approvalStage;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public String getRejectReason() {
        return rejectReason;
    }

    public Long getPaidBy() {
        return paidBy;
    }

    public Instant getPaidAt() {
        return paidAt;
    }

    public String getPaymentRef() {
        return paymentRef;
    }

    public Long getPaymentBatchId() {
        return paymentBatchId;
    }

    public void assignPaymentBatch(Long paymentBatchId) {
        this.paymentBatchId = paymentBatchId;
        this.updatedAt = Instant.now();
    }

    public String getBudgetMonth() {
        return budgetMonth;
    }

    public String getBudgetState() {
        return budgetState;
    }

    public String getVoucherObjectKey() {
        return voucherObjectKey;
    }

    public String getSemanticSummary() {
        return semanticSummary;
    }

    public Instant getSubmittedAt() {
        return submittedAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void moveTo(String nextStatus, String reason) {
        ClaimStatus current = ClaimStatus.parse(this.status);
        ClaimStatus target = ClaimStatus.parse(nextStatus);
        if (!current.canTransitionTo(target)) {
            throw new BusinessException(409, "非法的状态流转: " + this.status + " -> " + nextStatus);
        }
        this.status = nextStatus;
        this.rejectReason = reason;
        if (target == ClaimStatus.REJECTED || target == ClaimStatus.CANCELLED || target == ClaimStatus.APPROVED || target == ClaimStatus.PAID) {
            this.currentApproverId = null;
        }
        this.updatedAt = Instant.now();
    }

    public void updateRiskSummary(int riskScore, String highestRiskLevel) {
        this.riskScore = riskScore;
        this.highestRiskLevel = highestRiskLevel;
        this.updatedAt = Instant.now();
    }

    public void updateSemanticSummary(String summary) {
        if (summary != null && summary.length() > 250) {
            this.semanticSummary = summary.substring(0, 250);
        } else {
            this.semanticSummary = summary;
        }
    }

    public void updateBudgetState(String budgetMonth, String budgetState) {
        this.budgetMonth = budgetMonth;
        this.budgetState = budgetState;
        this.updatedAt = Instant.now();
    }

    public void setVoucherObjectKey(String voucherObjectKey) {
        this.voucherObjectKey = voucherObjectKey;
        this.updatedAt = Instant.now();
    }

    public void assignApprover(Long approverId, int stage) {
        this.currentApproverId = approverId;
        this.approvalStage = stage;
        this.updatedAt = Instant.now();
    }

    public void markPaid(Long operatorId, String paymentRef) {
        moveTo(PAID, null);
        this.paidBy = operatorId;
        this.paidAt = Instant.now();
        this.paymentRef = paymentRef;
        // 失效 APPROVED 阶段可能已懒生成的无流水旧凭证，确保 PAID 后重新归档带打款流水的完整凭证
        this.voucherObjectKey = null;
    }

    public void touchUpdatedAt() {
        this.updatedAt = Instant.now();
    }

    public void backdateForDemo(Instant submittedAt, Instant paidAt) {
        this.submittedAt = submittedAt;
        this.updatedAt = submittedAt;
        if (paidAt != null) {
            this.paidAt = paidAt;
        }
    }
}

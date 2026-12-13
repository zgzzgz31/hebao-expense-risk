package com.hebao.admin;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;

@Entity
@Table(name = "approval_flow_rule")
public class ApprovalFlowRule {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 64)
    private String name;

    @Column(name = "department_id")
    private Long departmentId;

    @Column(name = "expense_type_id")
    private Long expenseTypeId;

    @Column(name = "min_amount", nullable = false, precision = 12, scale = 2)
    private BigDecimal minAmount;

    @Column(name = "require_director", nullable = false)
    private boolean requireDirector;

    @Column(name = "require_finance_review", nullable = false)
    private boolean requireFinanceReview;

    @Column(nullable = false)
    private int priority;

    @Column(nullable = false)
    private boolean enabled;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public static ApprovalFlowRule create(
            String name,
            Long departmentId,
            Long expenseTypeId,
            BigDecimal minAmount,
            boolean requireDirector,
            boolean requireFinanceReview,
            int priority,
            boolean enabled
    ) {
        ApprovalFlowRule rule = new ApprovalFlowRule();
        rule.update(name, departmentId, expenseTypeId, minAmount, requireDirector, requireFinanceReview, priority, enabled);
        return rule;
    }

    public void update(
            String name,
            Long departmentId,
            Long expenseTypeId,
            BigDecimal minAmount,
            boolean requireDirector,
            boolean requireFinanceReview,
            int priority,
            boolean enabled
    ) {
        this.name = name;
        this.departmentId = departmentId;
        this.expenseTypeId = expenseTypeId;
        this.minAmount = minAmount == null ? BigDecimal.ZERO : minAmount;
        this.requireDirector = requireDirector;
        this.requireFinanceReview = requireFinanceReview;
        this.priority = priority;
        this.enabled = enabled;
        this.updatedAt = Instant.now();
    }

    public boolean matches(Long deptId, Long typeId, BigDecimal amount) {
        if (!enabled) {
            return false;
        }
        if (departmentId != null && !departmentId.equals(deptId)) {
            return false;
        }
        if (expenseTypeId != null && !expenseTypeId.equals(typeId)) {
            return false;
        }
        BigDecimal safeAmount = amount == null ? BigDecimal.ZERO : amount;
        return safeAmount.compareTo(minAmount == null ? BigDecimal.ZERO : minAmount) >= 0;
    }

    public Long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public Long getDepartmentId() {
        return departmentId;
    }

    public Long getExpenseTypeId() {
        return expenseTypeId;
    }

    public BigDecimal getMinAmount() {
        return minAmount;
    }

    public boolean isRequireDirector() {
        return requireDirector;
    }

    public boolean isRequireFinanceReview() {
        return requireFinanceReview;
    }

    public int getPriority() {
        return priority;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}

package com.hebao.admin;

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

@Entity
@Table(name = "department_budget")
public class DepartmentBudget {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Version
    @Column(nullable = false)
    private Long version;

    @Column(name = "department_id", nullable = false)
    private Long departmentId;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "budget_month", nullable = false, columnDefinition = "char(7)", length = 7)
    private String budgetMonth;

    @Column(name = "monthly_limit", nullable = false, precision = 14, scale = 2)
    private BigDecimal monthlyLimit;

    @Column(name = "frozen_amount", nullable = false, precision = 14, scale = 2)
    private BigDecimal frozenAmount;

    @Column(name = "spent_amount", nullable = false, precision = 14, scale = 2)
    private BigDecimal spentAmount;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public static DepartmentBudget create(Long departmentId, String budgetMonth, BigDecimal monthlyLimit) {
        DepartmentBudget budget = new DepartmentBudget();
        budget.departmentId = departmentId;
        budget.budgetMonth = budgetMonth;
        budget.monthlyLimit = monthlyLimit;
        budget.frozenAmount = BigDecimal.ZERO;
        budget.spentAmount = BigDecimal.ZERO;
        budget.updatedAt = Instant.now();
        return budget;
    }

    public boolean freeze(BigDecimal amount) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            return false;
        }
        this.frozenAmount = safe(this.frozenAmount).add(amount);
        this.updatedAt = Instant.now();
        return availableAmount().compareTo(BigDecimal.ZERO) < 0;
    }

    public void consumeFromFrozen(BigDecimal amount) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            return;
        }
        this.frozenAmount = safe(this.frozenAmount).subtract(amount).max(BigDecimal.ZERO);
        this.spentAmount = safe(this.spentAmount).add(amount);
        this.updatedAt = Instant.now();
    }

    public void releaseFrozen(BigDecimal amount) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            return;
        }
        this.frozenAmount = safe(this.frozenAmount).subtract(amount).max(BigDecimal.ZERO);
        this.updatedAt = Instant.now();
    }

    public BigDecimal availableAmount() {
        return safe(this.monthlyLimit).subtract(safe(this.frozenAmount)).subtract(safe(this.spentAmount));
    }

    public void updateLimit(BigDecimal monthlyLimit) {
        this.monthlyLimit = monthlyLimit;
        this.updatedAt = Instant.now();
    }

    private static BigDecimal safe(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    public Long getId() {
        return id;
    }

    public Long getVersion() {
        return version;
    }

    public Long getDepartmentId() {
        return departmentId;
    }

    public String getBudgetMonth() {
        return budgetMonth;
    }

    public BigDecimal getMonthlyLimit() {
        return monthlyLimit;
    }

    public BigDecimal getFrozenAmount() {
        return safe(frozenAmount);
    }

    public BigDecimal getSpentAmount() {
        return safe(spentAmount);
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}

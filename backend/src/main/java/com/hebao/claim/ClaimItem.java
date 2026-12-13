package com.hebao.claim;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.LocalDate;

@Entity
@Table(name = "claim_item")
public class ClaimItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "claim_id", nullable = false)
    private Long claimId;

    @Column(name = "expense_type_id", nullable = false)
    private Long expenseTypeId;

    @Column(nullable = false, precision = 12, scale = 2)
    private BigDecimal amount;

    @Column(length = 200)
    private String description;

    @Column(name = "occurred_date")
    private LocalDate occurredDate;

    public static ClaimItem create(
            Long claimId,
            Long expenseTypeId,
            BigDecimal amount,
            String description,
            LocalDate occurredDate
    ) {
        ClaimItem item = new ClaimItem();
        item.claimId = claimId;
        item.expenseTypeId = expenseTypeId;
        item.amount = amount;
        item.description = description;
        item.occurredDate = occurredDate;
        return item;
    }

    public Long getId() {
        return id;
    }

    public Long getClaimId() {
        return claimId;
    }

    public Long getExpenseTypeId() {
        return expenseTypeId;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public String getDescription() {
        return description;
    }

    public LocalDate getOccurredDate() {
        return occurredDate;
    }
}

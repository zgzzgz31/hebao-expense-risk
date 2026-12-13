package com.hebao.claim;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;

@Entity
@Table(name = "rule_setting")
public class RuleSetting {

    @Id
    @Column(name = "rule_code", length = 8)
    private String ruleCode;

    @Column(name = "manual_ratio", precision = 5, scale = 4)
    private BigDecimal manualRatio;

    @Column(name = "serial_days")
    private Integer serialDays;

    @Column(name = "frequent_days")
    private Integer frequentDays;

    @Column(name = "frequent_count")
    private Integer frequentCount;

    @Column(name = "large_amount", precision = 12, scale = 2)
    private BigDecimal largeAmount;

    @Column(name = "max_invoice_age_days")
    private Integer maxInvoiceAgeDays;

    @Column(nullable = false)
    private boolean enabled;

    public String getRuleCode() {
        return ruleCode;
    }

    public BigDecimal getManualRatio() {
        return manualRatio;
    }

    public Integer getSerialDays() {
        return serialDays;
    }

    public Integer getFrequentDays() {
        return frequentDays;
    }

    public Integer getFrequentCount() {
        return frequentCount;
    }

    public BigDecimal getLargeAmount() {
        return largeAmount;
    }

    public Integer getMaxInvoiceAgeDays() {
        return maxInvoiceAgeDays;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void update(
            BigDecimal manualRatio,
            Integer serialDays,
            Integer frequentDays,
            Integer frequentCount,
            BigDecimal largeAmount,
            Integer maxInvoiceAgeDays,
            Boolean enabled
    ) {
        if (manualRatio != null) {
            this.manualRatio = manualRatio;
        }
        if (serialDays != null) {
            this.serialDays = serialDays;
        }
        if (frequentDays != null) {
            this.frequentDays = frequentDays;
        }
        if (frequentCount != null) {
            this.frequentCount = frequentCount;
        }
        if (largeAmount != null) {
            this.largeAmount = largeAmount;
        }
        if (maxInvoiceAgeDays != null) {
            this.maxInvoiceAgeDays = maxInvoiceAgeDays;
        }
        if (enabled != null) {
            this.enabled = enabled;
        }
    }
}

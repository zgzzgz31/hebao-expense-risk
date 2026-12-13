package com.hebao.risk;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "custom_risk_rule")
public class CustomRiskRule {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "rule_code", nullable = false, unique = true, length = 16)
    private String ruleCode;

    @Column(nullable = false, length = 64)
    private String name;

    @Column(nullable = false, length = 500)
    private String expression;

    @Column(name = "risk_level", nullable = false, length = 16)
    private String riskLevel;

    @Column(name = "message_template", nullable = false, length = 255)
    private String messageTemplate;

    @Column(name = "score_weight", nullable = false)
    private int scoreWeight;

    @Column(nullable = false)
    private boolean enabled;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public static CustomRiskRule create(
            String ruleCode,
            String name,
            String expression,
            String riskLevel,
            String messageTemplate,
            int scoreWeight,
            boolean enabled
    ) {
        CustomRiskRule rule = new CustomRiskRule();
        rule.ruleCode = ruleCode;
        rule.update(name, expression, riskLevel, messageTemplate, scoreWeight, enabled);
        return rule;
    }

    public void update(
            String name,
            String expression,
            String riskLevel,
            String messageTemplate,
            int scoreWeight,
            boolean enabled
    ) {
        this.name = name;
        this.expression = expression;
        this.riskLevel = riskLevel;
        this.messageTemplate = messageTemplate;
        this.scoreWeight = scoreWeight;
        this.enabled = enabled;
        this.updatedAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public String getRuleCode() {
        return ruleCode;
    }

    public String getName() {
        return name;
    }

    public String getExpression() {
        return expression;
    }

    public String getRiskLevel() {
        return riskLevel;
    }

    public String getMessageTemplate() {
        return messageTemplate;
    }

    public int getScoreWeight() {
        return scoreWeight;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}

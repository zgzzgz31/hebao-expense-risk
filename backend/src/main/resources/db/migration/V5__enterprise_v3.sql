-- 企业智能报销与风控审核平台 v3 迁移

CREATE TABLE outbox_event (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    event_id VARCHAR(64) NOT NULL,
    aggregate_type VARCHAR(32) NOT NULL,
    aggregate_id BIGINT NOT NULL,
    exchange_name VARCHAR(64) NOT NULL,
    routing_key VARCHAR(64) NOT NULL,
    payload TEXT NOT NULL,
    trace_id VARCHAR(32) NULL,
    status VARCHAR(16) NOT NULL,
    retry_count INT NOT NULL DEFAULT 0,
    next_retry_at DATETIME(6) NOT NULL,
    last_error VARCHAR(255) NULL,
    created_at DATETIME(6) NOT NULL,
    sent_at DATETIME(6) NULL,
    UNIQUE KEY uk_outbox_event_id (event_id),
    KEY idx_outbox_poll (status, next_retry_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

ALTER TABLE department_budget
    ADD COLUMN frozen_amount DECIMAL(14, 2) NOT NULL DEFAULT 0.00,
    ADD COLUMN spent_amount DECIMAL(14, 2) NOT NULL DEFAULT 0.00,
    ADD COLUMN version BIGINT NOT NULL DEFAULT 0;

UPDATE department_budget db
SET spent_amount = COALESCE((
        SELECT SUM(c.claim_amount)
        FROM expense_claim c
        JOIN app_user u ON c.user_id = u.id
        WHERE u.department_id = db.department_id
          AND c.status IN ('APPROVED', 'PAID')
          AND DATE_FORMAT(CONVERT_TZ(c.submitted_at, '+00:00', '+08:00'), '%Y-%m') = db.budget_month
    ), 0.00),
    frozen_amount = COALESCE((
        SELECT SUM(c.claim_amount)
        FROM expense_claim c
        JOIN app_user u ON c.user_id = u.id
        WHERE u.department_id = db.department_id
          AND c.status IN ('RECOGNIZING', 'PENDING_FINANCE', 'PENDING_MANAGER')
          AND DATE_FORMAT(CONVERT_TZ(c.submitted_at, '+00:00', '+08:00'), '%Y-%m') = db.budget_month
    ), 0.00);

ALTER TABLE expense_claim
    ADD COLUMN budget_month CHAR(7) NULL,
    ADD COLUMN budget_state VARCHAR(16) NOT NULL DEFAULT 'NONE',
    ADD COLUMN voucher_object_key VARCHAR(255) NULL,
    ADD COLUMN semantic_summary VARCHAR(255) NULL;

UPDATE expense_claim
SET budget_month = DATE_FORMAT(CONVERT_TZ(submitted_at, '+00:00', '+08:00'), '%Y-%m'),
    budget_state = CASE
        WHEN status IN ('APPROVED', 'PAID') THEN 'CONSUMED'
        WHEN status IN ('RECOGNIZING', 'PENDING_FINANCE', 'PENDING_MANAGER') THEN 'FROZEN'
        ELSE 'RELEASED'
    END
WHERE budget_month IS NULL;

CREATE TABLE claim_item (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    claim_id BIGINT NOT NULL,
    expense_type_id BIGINT NOT NULL,
    amount DECIMAL(12, 2) NOT NULL,
    description VARCHAR(200) NULL,
    occurred_date DATE NULL,
    KEY idx_claim_item_claim (claim_id),
    CONSTRAINT fk_claim_item_claim FOREIGN KEY (claim_id) REFERENCES expense_claim (id),
    CONSTRAINT fk_claim_item_type FOREIGN KEY (expense_type_id) REFERENCES expense_type (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

INSERT INTO claim_item (claim_id, expense_type_id, amount, description, occurred_date)
SELECT id, expense_type_id, claim_amount, reason, DATE(CONVERT_TZ(submitted_at, '+00:00', '+08:00'))
FROM expense_claim;

CREATE TABLE approval_flow_rule (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    name VARCHAR(64) NOT NULL,
    department_id BIGINT NULL,
    expense_type_id BIGINT NULL,
    min_amount DECIMAL(12, 2) NOT NULL DEFAULT 0.00,
    require_director TINYINT NOT NULL DEFAULT 0,
    require_finance_review TINYINT NOT NULL DEFAULT 0,
    priority INT NOT NULL DEFAULT 100,
    enabled TINYINT NOT NULL DEFAULT 1,
    updated_at DATETIME(6) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

INSERT INTO approval_flow_rule (name, department_id, expense_type_id, min_amount, require_director, require_finance_review, priority, enabled, updated_at) VALUES
    ('办公大额财务必审流', NULL, 4, 800.00, 1, 1, 10, 1, NOW(6)),
    ('大额报销双级审批流', NULL, NULL, 5000.00, 1, 0, 20, 1, NOW(6)),
    ('默认直属主管审批流', NULL, NULL, 0.00, 0, 0, 100, 1, NOW(6));

INSERT INTO rule_setting (rule_code, enabled) VALUES ('R011', 1);

CREATE TABLE custom_risk_rule (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    rule_code VARCHAR(16) NOT NULL,
    name VARCHAR(64) NOT NULL,
    expression VARCHAR(500) NOT NULL,
    risk_level VARCHAR(16) NOT NULL,
    message_template VARCHAR(255) NOT NULL,
    score_weight INT NOT NULL DEFAULT 20,
    enabled TINYINT NOT NULL DEFAULT 1,
    updated_at DATETIME(6) NOT NULL,
    UNIQUE KEY uk_custom_rule_code (rule_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

INSERT INTO custom_risk_rule (rule_code, name, expression, risk_level, message_template, score_weight, enabled, updated_at) VALUES
    ('C001', '多票高额预警', '#claimAmount >= 1500 && #invoiceCount >= 3', 'MANUAL', '多张发票聚合高额报销，请财务核对明细', 20, 1, NOW(6)),
    ('C002', '敏感消费词预警', '#reason.contains(''烟酒'') || #reason.contains(''礼品卡'') || #reason.contains(''购物卡'')', 'MANUAL', '报销事由包含敏感消费词，请财务复核真实用途', 25, 1, NOW(6));

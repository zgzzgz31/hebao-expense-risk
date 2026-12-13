-- 企业级智能报销与风控审核平台升级迁移 V4

ALTER TABLE expense_claim
    ADD COLUMN version BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN risk_score INT NOT NULL DEFAULT 0,
    ADD COLUMN highest_risk_level VARCHAR(16) NULL,
    ADD COLUMN current_approver_id BIGINT NULL,
    ADD COLUMN approval_stage TINYINT NOT NULL DEFAULT 0,
    ADD COLUMN idempotency_key VARCHAR(64) NULL,
    ADD COLUMN paid_by BIGINT NULL,
    ADD COLUMN paid_at DATETIME(6) NULL,
    ADD COLUMN payment_ref VARCHAR(64) NULL,
    ADD UNIQUE KEY uk_claim_idempotency (user_id, idempotency_key),
    ADD KEY idx_claim_user_submitted (user_id, submitted_at),
    ADD KEY idx_claim_status_submitted (status, submitted_at),
    ADD KEY idx_claim_approver_status (current_approver_id, status),
    ADD KEY idx_claim_risk (highest_risk_level),
    ADD CONSTRAINT fk_claim_current_approver FOREIGN KEY (current_approver_id) REFERENCES app_user (id),
    ADD CONSTRAINT fk_claim_paid_by FOREIGN KEY (paid_by) REFERENCES app_user (id);

ALTER TABLE invoice
    ADD COLUMN recognized_buyer_tax_no VARCHAR(32) NULL,
    ADD COLUMN confirmed_buyer_tax_no VARCHAR(32) NULL,
    ADD COLUMN file_original_name VARCHAR(255) NULL,
    ADD KEY idx_invoice_claim (claim_id),
    ADD KEY idx_invoice_sha256 (file_sha256),
    ADD KEY idx_invoice_occupy_seller (occupy_flag, recognized_seller_tax_no, recognized_date);

ALTER TABLE risk_hit
    ADD KEY idx_risk_hit_claim (claim_id),
    ADD KEY idx_risk_hit_rule (rule_code);

ALTER TABLE operation_log
    ADD KEY idx_op_log_claim_created (claim_id, created_at);

ALTER TABLE notification
    ADD KEY idx_notice_user_read_created (user_id, read_flag, created_at);

ALTER TABLE rule_setting
    ADD COLUMN max_invoice_age_days INT NULL;

INSERT INTO rule_setting (rule_code, max_invoice_age_days, enabled) VALUES
    ('R009', 180, 1),
    ('R010', NULL, 1);

CREATE TABLE department_budget (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    department_id BIGINT NOT NULL,
    budget_month CHAR(7) NOT NULL,
    monthly_limit DECIMAL(14, 2) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    UNIQUE KEY uk_dept_month (department_id, budget_month),
    CONSTRAINT fk_budget_dept FOREIGN KEY (department_id) REFERENCES department (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

INSERT INTO department_budget (department_id, budget_month, monthly_limit, updated_at) VALUES
    (1, '2026-12', 50000.00, NOW(6)),
    (2, '2026-12', 30000.00, NOW(6)),
    (3, '2026-12', 80000.00, NOW(6));

-- 为已有单据回填最高风险等级和风险分
UPDATE expense_claim c
SET highest_risk_level = (
        SELECT CASE
                   WHEN SUM(CASE WHEN rh.level = 'REJECT' THEN 1 ELSE 0 END) > 0 THEN 'REJECT'
                   WHEN SUM(CASE WHEN rh.level = 'MANUAL' THEN 1 ELSE 0 END) > 0 THEN 'MANUAL'
                   ELSE NULL
               END
        FROM risk_hit rh
        WHERE rh.claim_id = c.id
    ),
    risk_score = COALESCE((
        SELECT LEAST(100, SUM(CASE WHEN rh.level = 'REJECT' THEN 50 ELSE 25 END))
        FROM risk_hit rh
        WHERE rh.claim_id = c.id
    ), 0);

-- 为已有 PENDING_MANAGER 的单据回填当前审批人
UPDATE expense_claim c
    JOIN app_user u ON c.user_id = u.id
SET c.current_approver_id = u.manager_id,
    c.approval_stage = 1
WHERE c.status = 'PENDING_MANAGER' AND c.current_approver_id IS NULL;

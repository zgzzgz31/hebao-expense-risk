-- 企业智能报销与风控审核平台 v4 迁移（AI防伪、电子票夹、批量付款、反舞弊风控 R012-R014）

ALTER TABLE invoice
    ADD COLUMN tamper_risk_score INT NOT NULL DEFAULT 0,
    ADD COLUMN tamper_notes VARCHAR(255) NULL;

ALTER TABLE expense_claim
    ADD COLUMN payment_batch_id BIGINT NULL;

CREATE TABLE invoice_wallet (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    uploaded_file_id BIGINT NOT NULL,
    file_object_key VARCHAR(255) NOT NULL,
    file_sha256 CHAR(64) NOT NULL,
    content_type VARCHAR(64) NOT NULL,
    file_original_name VARCHAR(255) NOT NULL,
    invoice_code VARCHAR(32) NULL,
    invoice_number VARCHAR(32) NULL,
    invoice_date DATE NULL,
    seller_name VARCHAR(128) NULL,
    seller_tax_no VARCHAR(32) NULL,
    buyer_name VARCHAR(128) NULL,
    buyer_tax_no VARCHAR(32) NULL,
    amount DECIMAL(12, 2) NULL,
    tax DECIMAL(12, 2) NULL,
    total DECIMAL(12, 2) NULL,
    tamper_risk_score INT NOT NULL DEFAULT 0,
    tamper_notes VARCHAR(255) NULL,
    suggested_expense_type_id BIGINT NULL,
    source_mode VARCHAR(32) NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'AVAILABLE',
    claim_id BIGINT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    UNIQUE KEY uk_wallet_uploaded_file (uploaded_file_id),
    KEY idx_wallet_user_status (user_id, status),
    KEY idx_wallet_sha256 (file_sha256),
    KEY idx_wallet_claim (claim_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE payment_batch (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    batch_no VARCHAR(32) NOT NULL,
    operator_id BIGINT NOT NULL,
    channel VARCHAR(32) NOT NULL DEFAULT 'CORPORATE_BANK',
    claim_count INT NOT NULL,
    total_amount DECIMAL(14, 2) NOT NULL,
    status VARCHAR(16) NOT NULL,
    bank_ref VARCHAR(64) NULL,
    remark VARCHAR(255) NULL,
    created_at DATETIME(6) NOT NULL,
    completed_at DATETIME(6) NULL,
    UNIQUE KEY uk_payment_batch_no (batch_no),
    KEY idx_payment_batch_created (created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

INSERT INTO rule_setting (rule_code, enabled) VALUES
    ('R012', 1),
    ('R013', 1),
    ('R014', 1);

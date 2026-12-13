-- user 是 MySQL 保留字，账号表使用 app_user。

CREATE TABLE department (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    name VARCHAR(64) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE app_user (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    username VARCHAR(64) NOT NULL,
    password_hash VARCHAR(100) NOT NULL,
    display_name VARCHAR(64) NOT NULL,
    role VARCHAR(16) NOT NULL,
    department_id BIGINT NOT NULL,
    manager_id BIGINT NULL,
    enabled TINYINT NOT NULL DEFAULT 1,
    UNIQUE KEY uk_app_user_username (username),
    CONSTRAINT fk_app_user_department FOREIGN KEY (department_id) REFERENCES department (id),
    CONSTRAINT fk_app_user_manager FOREIGN KEY (manager_id) REFERENCES app_user (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE expense_type (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    name VARCHAR(64) NOT NULL,
    limit_amount DECIMAL(12, 2) NOT NULL,
    enabled TINYINT NOT NULL DEFAULT 1
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE system_setting (
    id TINYINT PRIMARY KEY,
    company_name VARCHAR(128) NOT NULL,
    buyer_name VARCHAR(128) NOT NULL,
    buyer_tax_no VARCHAR(32) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE rule_setting (
    rule_code VARCHAR(8) PRIMARY KEY,
    manual_ratio DECIMAL(5, 4) NULL,
    serial_days INT NULL,
    frequent_days INT NULL,
    frequent_count INT NULL,
    large_amount DECIMAL(12, 2) NULL,
    enabled TINYINT NOT NULL DEFAULT 1
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE expense_claim (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    claim_no VARCHAR(16) NOT NULL,
    user_id BIGINT NOT NULL,
    expense_type_id BIGINT NOT NULL,
    reason VARCHAR(200) NOT NULL,
    claim_amount DECIMAL(12, 2) NOT NULL,
    status VARCHAR(32) NOT NULL,
    reject_reason VARCHAR(255) NULL,
    submitted_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    UNIQUE KEY uk_expense_claim_no (claim_no),
    KEY idx_expense_claim_user (user_id),
    KEY idx_expense_claim_status (status),
    CONSTRAINT fk_expense_claim_user FOREIGN KEY (user_id) REFERENCES app_user (id),
    CONSTRAINT fk_expense_claim_type FOREIGN KEY (expense_type_id) REFERENCES expense_type (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE invoice (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    claim_id BIGINT NOT NULL,
    file_object_key VARCHAR(255) NOT NULL,
    file_sha256 CHAR(64) NOT NULL,
    content_type VARCHAR(64) NOT NULL,
    normalized_no VARCHAR(160) NULL,
    occupy_flag TINYINT NULL,
    recognized_code VARCHAR(32) NULL,
    recognized_number VARCHAR(32) NULL,
    recognized_date DATE NULL,
    recognized_seller_name VARCHAR(128) NULL,
    recognized_seller_tax_no VARCHAR(32) NULL,
    recognized_buyer_name VARCHAR(128) NULL,
    recognized_amount DECIMAL(12, 2) NULL,
    recognized_tax DECIMAL(12, 2) NULL,
    recognized_total DECIMAL(12, 2) NULL,
    confirmed_code VARCHAR(32) NULL,
    confirmed_number VARCHAR(32) NULL,
    confirmed_date DATE NULL,
    confirmed_seller_name VARCHAR(128) NULL,
    confirmed_seller_tax_no VARCHAR(32) NULL,
    confirmed_buyer_name VARCHAR(128) NULL,
    confirmed_amount DECIMAL(12, 2) NULL,
    confirmed_tax DECIMAL(12, 2) NULL,
    confirmed_total DECIMAL(12, 2) NULL,
    confirmed_by BIGINT NULL,
    confirmed_at DATETIME(6) NULL,
    UNIQUE KEY uk_invoice_occupy (normalized_no, occupy_flag),
    CONSTRAINT fk_invoice_claim FOREIGN KEY (claim_id) REFERENCES expense_claim (id),
    CONSTRAINT fk_invoice_confirmed_by FOREIGN KEY (confirmed_by) REFERENCES app_user (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE risk_hit (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    claim_id BIGINT NOT NULL,
    invoice_id BIGINT NULL,
    rule_code VARCHAR(8) NOT NULL,
    level VARCHAR(16) NOT NULL,
    message VARCHAR(255) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    CONSTRAINT fk_risk_hit_claim FOREIGN KEY (claim_id) REFERENCES expense_claim (id),
    CONSTRAINT fk_risk_hit_invoice FOREIGN KEY (invoice_id) REFERENCES invoice (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE operation_log (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    claim_id BIGINT NOT NULL,
    operator_id BIGINT NULL,
    action VARCHAR(32) NOT NULL,
    detail VARCHAR(255) NULL,
    created_at DATETIME(6) NOT NULL,
    CONSTRAINT fk_operation_log_claim FOREIGN KEY (claim_id) REFERENCES expense_claim (id),
    CONSTRAINT fk_operation_log_operator FOREIGN KEY (operator_id) REFERENCES app_user (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE notification (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    claim_id BIGINT NULL,
    title VARCHAR(128) NOT NULL,
    read_flag TINYINT NOT NULL DEFAULT 0,
    created_at DATETIME(6) NOT NULL,
    CONSTRAINT fk_notification_user FOREIGN KEY (user_id) REFERENCES app_user (id),
    CONSTRAINT fk_notification_claim FOREIGN KEY (claim_id) REFERENCES expense_claim (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

INSERT INTO department (id, name) VALUES
    (1, '管理部'),
    (2, '财务部'),
    (3, '研发部');

INSERT INTO expense_type (name, limit_amount, enabled) VALUES
    ('交通', 500.00, 1),
    ('餐饮', 200.00, 1),
    ('住宿', 800.00, 1),
    ('办公', 1000.00, 1);

INSERT INTO system_setting (id, company_name, buyer_name, buyer_tax_no) VALUES
    (1, '星澜科技', '星澜科技', '91310000MOCK00001X');

INSERT INTO rule_setting (rule_code, manual_ratio, serial_days, frequent_days, frequent_count, large_amount, enabled) VALUES
    ('R001', NULL, NULL, NULL, NULL, NULL, 1),
    ('R002', NULL, NULL, NULL, NULL, NULL, 1),
    ('R003', NULL, NULL, NULL, NULL, NULL, 1),
    ('R004', 0.2000, NULL, NULL, NULL, NULL, 1),
    ('R005', NULL, 3, NULL, NULL, NULL, 1),
    ('R006', NULL, NULL, NULL, NULL, NULL, 1),
    ('R007', NULL, NULL, 7, 5, NULL, 1),
    ('R008', NULL, NULL, NULL, NULL, 5000.00, 1);

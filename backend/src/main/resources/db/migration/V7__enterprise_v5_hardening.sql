-- 企业智能报销与风控审核平台 v5 审计加固迁移（字段扩长、令牌版本吊销、生成列复合索引、SHA256防重唯一索引）

ALTER TABLE risk_hit
    MODIFY COLUMN rule_code VARCHAR(16) NOT NULL;

ALTER TABLE app_user
    ADD COLUMN token_version INT NOT NULL DEFAULT 0;

-- 清理历史可能存在的同文件哈希重复占用脏数据后再加唯一约束
UPDATE invoice i1
    JOIN invoice i2
    ON i1.file_sha256 = i2.file_sha256
        AND i1.occupy_flag = 1
        AND i2.occupy_flag = 1
        AND i1.id > i2.id
SET i1.occupy_flag = NULL;

ALTER TABLE invoice
    ADD COLUMN effective_seller_tax_no VARCHAR(32) GENERATED ALWAYS AS (COALESCE(confirmed_seller_tax_no, recognized_seller_tax_no)) STORED,
    ADD COLUMN effective_date DATE GENERATED ALWAYS AS (COALESCE(confirmed_date, recognized_date)) STORED,
    ADD COLUMN effective_seller_name VARCHAR(128) GENERATED ALWAYS AS (COALESCE(confirmed_seller_name, recognized_seller_name)) STORED,
    DROP INDEX idx_invoice_occupy_seller,
    ADD INDEX idx_invoice_occupy_eff_seller (occupy_flag, effective_seller_tax_no, effective_date),
    ADD INDEX idx_invoice_object_key (file_object_key),
    ADD UNIQUE KEY uk_invoice_sha_occupy (file_sha256, occupy_flag);

ALTER TABLE expense_claim
    ADD INDEX idx_claim_payment_batch (payment_batch_id),
    ADD INDEX idx_claim_submitted_at (submitted_at);

ALTER TABLE uploaded_file
    ADD INDEX idx_uploaded_file_claim_created (claim_id, created_at);

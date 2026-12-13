CREATE TABLE uploaded_file (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    object_key VARCHAR(255) NOT NULL,
    sha256 CHAR(64) NOT NULL,
    content_type VARCHAR(64) NOT NULL,
    original_name VARCHAR(255) NOT NULL,
    size_bytes BIGINT NOT NULL,
    uploader_id BIGINT NOT NULL,
    claim_id BIGINT NULL,
    created_at DATETIME(6) NOT NULL,
    KEY idx_uploaded_file_uploader (uploader_id),
    CONSTRAINT fk_uploaded_file_uploader FOREIGN KEY (uploader_id) REFERENCES app_user (id),
    CONSTRAINT fk_uploaded_file_claim FOREIGN KEY (claim_id) REFERENCES expense_claim (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

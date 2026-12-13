package com.hebao.file;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;

@Entity
@Table(name = "uploaded_file")
public class UploadedFile {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "object_key", nullable = false)
    private String objectKey;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(nullable = false, columnDefinition = "char(64)", length = 64)
    private String sha256;

    @Column(name = "content_type", nullable = false, length = 64)
    private String contentType;

    @Column(name = "original_name", nullable = false)
    private String originalName;

    @Column(name = "size_bytes", nullable = false)
    private long sizeBytes;

    @Column(name = "uploader_id", nullable = false)
    private Long uploaderId;

    @Column(name = "claim_id")
    private Long claimId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    public static UploadedFile create(
            String objectKey,
            String sha256,
            String contentType,
            String originalName,
            long sizeBytes,
            Long uploaderId
    ) {
        UploadedFile file = new UploadedFile();
        file.objectKey = objectKey;
        file.sha256 = sha256;
        file.contentType = contentType;
        file.originalName = originalName;
        file.sizeBytes = sizeBytes;
        file.uploaderId = uploaderId;
        file.createdAt = Instant.now();
        return file;
    }

    public Long getId() {
        return id;
    }

    public String getObjectKey() {
        return objectKey;
    }

    public String getSha256() {
        return sha256;
    }

    public String getContentType() {
        return contentType;
    }

    public String getOriginalName() {
        return originalName;
    }

    public long getSizeBytes() {
        return sizeBytes;
    }

    public Long getUploaderId() {
        return uploaderId;
    }

    public Long getClaimId() {
        return claimId;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}

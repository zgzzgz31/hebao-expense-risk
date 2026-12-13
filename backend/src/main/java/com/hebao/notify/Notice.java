package com.hebao.notify;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "notification")
public class Notice {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "claim_id")
    private Long claimId;

    @Column(nullable = false, length = 128)
    private String title;

    @Column(name = "read_flag", nullable = false)
    private boolean readFlag;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    public static Notice create(Long userId, Long claimId, String title) {
        Notice notice = new Notice();
        notice.userId = userId;
        notice.claimId = claimId;
        notice.title = title;
        notice.createdAt = Instant.now();
        return notice;
    }

    public Long getId() {
        return id;
    }

    public Long getUserId() {
        return userId;
    }

    public Long getClaimId() {
        return claimId;
    }

    public String getTitle() {
        return title;
    }

    public boolean isReadFlag() {
        return readFlag;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void markRead() {
        this.readFlag = true;
    }
}

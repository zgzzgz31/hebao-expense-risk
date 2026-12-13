package com.hebao.notify;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.util.List;

public interface NotificationRepository extends JpaRepository<Notice, Long> {

    List<Notice> findByUserIdOrderByCreatedAtDesc(Long userId);

    Page<Notice> findByUserIdOrderByCreatedAtDesc(Long userId, Pageable pageable);

    Page<Notice> findByUserIdAndReadFlagFalseOrderByCreatedAtDesc(Long userId, Pageable pageable);

    long countByUserIdAndReadFlagFalse(Long userId);

    @Modifying
    @Query("update Notice n set n.readFlag = true where n.userId = :userId and n.readFlag = false")
    int markAllReadByUserId(Long userId);
}

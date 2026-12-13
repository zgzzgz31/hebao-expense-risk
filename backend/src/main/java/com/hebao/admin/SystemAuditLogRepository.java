package com.hebao.admin;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface SystemAuditLogRepository extends MongoRepository<SystemAuditLogDocument, String> {

    Page<SystemAuditLogDocument> findAllByOrderByCreatedAtDesc(Pageable pageable);
}

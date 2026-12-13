package com.hebao.risk;

import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;

public interface RiskAuditSnapshotRepository extends MongoRepository<RiskAuditSnapshotDocument, String> {

    List<RiskAuditSnapshotDocument> findByClaimIdOrderByCreatedAtDesc(Long claimId);
}

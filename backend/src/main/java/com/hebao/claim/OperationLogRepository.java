package com.hebao.claim;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface OperationLogRepository extends JpaRepository<OperationLog, Long> {

    List<OperationLog> findByClaimIdOrderByCreatedAtAsc(Long claimId);

    boolean existsByClaimIdAndOperatorId(Long claimId, Long operatorId);

    boolean existsByClaimIdAndAction(Long claimId, String action);
}

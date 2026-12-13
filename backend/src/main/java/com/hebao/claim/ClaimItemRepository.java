package com.hebao.claim;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public interface ClaimItemRepository extends JpaRepository<ClaimItem, Long> {

    List<ClaimItem> findByClaimIdOrderByIdAsc(Long claimId);

    @Query(value = """
            SELECT COUNT(*) AS cnt, COALESCE(SUM(per_claim.cat_sum), 0) AS total_sum
            FROM (
                SELECT c.id AS claim_id, SUM(COALESCE(ci.amount, c.claim_amount)) AS cat_sum
                FROM expense_claim c
                LEFT JOIN claim_item ci ON ci.claim_id = c.id
                WHERE c.user_id = :userId
                  AND c.id <> :excludeClaimId
                  AND c.status NOT IN ('CANCELLED', 'REJECTED')
                  AND c.submitted_at >= :since
                  AND COALESCE(ci.expense_type_id, c.expense_type_id) = :expenseTypeId
                GROUP BY c.id
                HAVING SUM(COALESCE(ci.amount, c.claim_amount)) <= :limitAmount
            ) per_claim
            """, nativeQuery = true)
    List<Object[]> countAndSumRecentCategoryBelowLimit(
            Long userId,
            Long expenseTypeId,
            Long excludeClaimId,
            Instant since,
            BigDecimal limitAmount
    );
}

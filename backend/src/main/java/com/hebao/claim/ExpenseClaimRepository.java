package com.hebao.claim;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ExpenseClaimRepository extends JpaRepository<ExpenseClaim, Long>, JpaSpecificationExecutor<ExpenseClaim> {

    List<ExpenseClaim> findByUserIdOrderBySubmittedAtDesc(Long userId);

    List<ExpenseClaim> findByUserIdInOrderBySubmittedAtDesc(Collection<Long> userIds);

    List<ExpenseClaim> findAllByOrderBySubmittedAtDesc();

    List<ExpenseClaim> findByStatusOrderBySubmittedAtAsc(String status);

    List<ExpenseClaim> findByStatusInOrderBySubmittedAtDesc(Collection<String> statuses);

    Page<ExpenseClaim> findByStatusIn(Collection<String> statuses, Pageable pageable);

    List<ExpenseClaim> findByStatusAndCurrentApproverIdOrderBySubmittedAtAsc(String status, Long currentApproverId);

    Optional<ExpenseClaim> findByUserIdAndIdempotencyKey(Long userId, String idempotencyKey);

    Optional<ExpenseClaim> findByClaimNo(String claimNo);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select claim from ExpenseClaim claim where claim.id = :id")
    Optional<ExpenseClaim> lockById(Long id);

    @Query("""
            select count(claim) from ExpenseClaim claim
            where claim.userId = :userId and claim.status <> 'CANCELLED' and claim.submittedAt >= :since
            """)
    long countRecent(Long userId, Instant since);

    @Query("""
            select count(claim), coalesce(sum(claim.claimAmount), 0)
            from ExpenseClaim claim
            where claim.userId = :userId
              and claim.expenseTypeId = :expenseTypeId
              and claim.id <> :excludeClaimId
              and claim.status not in ('CANCELLED', 'REJECTED')
              and claim.submittedAt >= :since
              and claim.claimAmount <= :limitAmount
            """)
    List<Object[]> countAndSumRecentBelowLimit(
            Long userId,
            Long expenseTypeId,
            Long excludeClaimId,
            Instant since,
            BigDecimal limitAmount
    );

    @Query("""
            select count(claim), coalesce(avg(claim.claimAmount), 0)
            from ExpenseClaim claim
            where claim.userId = :userId
              and claim.expenseTypeId = :expenseTypeId
              and claim.id <> :excludeClaimId
              and claim.status in ('APPROVED', 'PAID')
            """)
    List<Object[]> userHistoryStats(Long userId, Long expenseTypeId, Long excludeClaimId);

    List<ExpenseClaim> findByPaymentBatchIdOrderByIdAsc(Long paymentBatchId);

    List<ExpenseClaim> findByPaymentBatchIdInOrderByIdAsc(Collection<Long> paymentBatchIds);

    @Query("""
            select claim.status, count(claim), coalesce(sum(claim.claimAmount), 0)
            from ExpenseClaim claim
            group by claim.status
            """)
    List<Object[]> countAndSumByStatus();

    @Query("""
            select claim.highestRiskLevel, count(claim)
            from ExpenseClaim claim
            where claim.highestRiskLevel is not null
            group by claim.highestRiskLevel
            """)
    List<Object[]> countByRiskLevel();

    @Query("""
            select claim.expenseTypeId, coalesce(sum(claim.claimAmount), 0)
            from ExpenseClaim claim
            where claim.status in ('APPROVED', 'PAID')
            group by claim.expenseTypeId
            """)
    List<Object[]> sumApprovedAmountByExpenseType();

    @Query(value = """
            SELECT MAX(CAST(SUBSTRING(c.claim_no, 11) AS UNSIGNED))
            FROM expense_claim c
            WHERE c.claim_no LIKE CONCAT(:prefix, '%')
              AND CHAR_LENGTH(c.claim_no) IN (14, 16)
              AND SUBSTRING(c.claim_no, 11) REGEXP '^[0-9]+$'
            """, nativeQuery = true)
    Long findMaxClaimSequenceByPrefix(String prefix);

    @Modifying
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @Query("update ExpenseClaim c set c.voucherObjectKey = :voucherObjectKey where c.id = :id")
    int updateVoucherObjectKey(Long id, String voucherObjectKey);

    @Query(value = """
            SELECT c.status,
                   COUNT(*) AS cnt,
                   COALESCE(SUM(c.claim_amount), 0) AS sum_amt,
                   COALESCE(SUM(CASE WHEN c.highest_risk_level = 'MANUAL'
                                       OR c.status = 'PENDING_FINANCE'
                                       OR EXISTS (SELECT 1 FROM operation_log ol WHERE ol.claim_id = c.id AND ol.action = 'TO_FINANCE')
                                     THEN 1 ELSE 0 END), 0) AS manual_cnt,
                   COALESCE(SUM(CASE WHEN c.risk_score = 0
                                       AND c.highest_risk_level IS NULL
                                       AND c.status IN ('PENDING_MANAGER', 'APPROVED', 'PAID')
                                       AND NOT EXISTS (SELECT 1 FROM operation_log ol WHERE ol.claim_id = c.id AND ol.action = 'TO_FINANCE')
                                     THEN 1 ELSE 0 END), 0) AS auto_pass_cnt
            FROM expense_claim c
            JOIN app_user u ON c.user_id = u.id
            WHERE (:deptId IS NULL OR u.department_id = :deptId)
            GROUP BY c.status
            """, nativeQuery = true)
    List<Object[]> aggregateStatusFunnelScoped(Long deptId);

    @Query(value = """
            SELECT DATE_FORMAT(CONVERT_TZ(c.submitted_at, '+00:00', '+08:00'), '%Y-%m') AS ym,
                   COUNT(*) AS cnt,
                   COALESCE(SUM(c.claim_amount), 0) AS total_amt,
                   COALESCE(SUM(CASE WHEN c.status IN ('APPROVED', 'PAID') THEN c.claim_amount ELSE 0 END), 0) AS approved_amt
            FROM expense_claim c
            JOIN app_user u ON c.user_id = u.id
            WHERE c.submitted_at >= :since
              AND (:deptId IS NULL OR u.department_id = :deptId)
            GROUP BY ym
            """, nativeQuery = true)
    List<Object[]> aggregateMonthlyTrendScoped(Instant since, Long deptId);

    @Query(value = """
            SELECT COALESCE(ci.expense_type_id, c.expense_type_id) AS type_id,
                   COALESCE(SUM(COALESCE(ci.amount, c.claim_amount)), 0) AS total_amt
            FROM expense_claim c
            JOIN app_user u ON c.user_id = u.id
            LEFT JOIN claim_item ci ON ci.claim_id = c.id
            WHERE c.status IN ('APPROVED', 'PAID')
              AND (:deptId IS NULL OR u.department_id = :deptId)
            GROUP BY COALESCE(ci.expense_type_id, c.expense_type_id)
            """, nativeQuery = true)
    List<Object[]> sumApprovedAmountByCategoryScoped(Long deptId);

    @Query(value = """
            SELECT c.user_id,
                   c.expense_type_id,
                   COUNT(*) AS cnt,
                   COALESCE(SUM(c.claim_amount), 0) AS sum_amt
            FROM expense_claim c
            JOIN app_user u ON c.user_id = u.id
            JOIN expense_type et ON c.expense_type_id = et.id
            WHERE c.status NOT IN ('CANCELLED', 'REJECTED')
              AND c.submitted_at >= :since
              AND c.claim_amount <= et.limit_amount
              AND (:deptId IS NULL OR u.department_id = :deptId)
            GROUP BY c.user_id, c.expense_type_id, et.limit_amount
            HAVING COUNT(*) >= 2 AND SUM(c.claim_amount) > et.limit_amount * 1.20
            ORDER BY sum_amt DESC
            LIMIT 12
            """, nativeQuery = true)
    List<Object[]> findSplitClaimClustersScoped(Instant since, Long deptId);

    @Query(value = """
            SELECT u.department_id, COALESCE(SUM(c.claim_amount), 0)
            FROM expense_claim c
            JOIN app_user u ON c.user_id = u.id
            WHERE c.status IN ('APPROVED', 'PAID')
              AND c.submitted_at >= :start AND c.submitted_at < :end
            GROUP BY u.department_id
            """, nativeQuery = true)
    List<Object[]> sumApprovedAmountByDepartmentBetween(Instant start, Instant end);

    @Query(value = """
            SELECT DATE_FORMAT(CONVERT_TZ(submitted_at, '+00:00', '+08:00'), '%Y-%m-%d') AS day_str,
                   COUNT(*) AS cnt,
                   COALESCE(SUM(claim_amount), 0) AS amt
            FROM expense_claim
            WHERE submitted_at >= :since
            GROUP BY day_str
            ORDER BY day_str ASC
            """, nativeQuery = true)
    List<Object[]> countDailySince(Instant since);
}

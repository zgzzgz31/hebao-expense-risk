package com.hebao.claim;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;

public interface InvoiceRecordRepository extends JpaRepository<InvoiceRecord, Long> {

    List<InvoiceRecord> findByClaimId(Long claimId);

    boolean existsByFileObjectKey(String fileObjectKey);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select invoice from InvoiceRecord invoice where invoice.claimId = :claimId")
    List<InvoiceRecord> lockByClaimId(Long claimId);

    @Query("select invoice from InvoiceRecord invoice where invoice.occupyFlag = 1 and invoice.claimId <> :claimId")
    List<InvoiceRecord> findOccupiedExcept(Long claimId);

    @Query("""
            select invoice from InvoiceRecord invoice
            where invoice.occupyFlag = 1
              and invoice.claimId <> :excludeClaimId
              and invoice.normalizedNo in :normalizedNos
            """)
    List<InvoiceRecord> findOccupiedByNormalizedNoIn(Collection<String> normalizedNos, Long excludeClaimId);

    @Query("""
            select invoice from InvoiceRecord invoice
            where invoice.occupyFlag = 1
              and invoice.claimId <> :excludeClaimId
              and invoice.fileSha256 in :sha256s
            """)
    List<InvoiceRecord> findOccupiedByFileSha256In(Collection<String> sha256s, Long excludeClaimId);

    @Query("""
            select invoice from InvoiceRecord invoice
            where invoice.occupyFlag = 1
              and invoice.claimId <> :excludeClaimId
              and invoice.effectiveSellerTaxNoCol in :sellerTaxNos
              and invoice.effectiveDateCol between :minDate and :maxDate
            """)
    List<InvoiceRecord> findOccupiedForSerial(
            Collection<String> sellerTaxNos,
            LocalDate minDate,
            LocalDate maxDate,
            Long excludeClaimId
    );

    @Query(value = """
            SELECT c.user_id,
                   TRIM(i.effective_seller_name) AS seller_name,
                   COUNT(*) AS inv_cnt,
                   COALESCE(SUM(COALESCE(i.confirmed_total, i.recognized_total, c.claim_amount)), 0) AS total_amt,
                   COALESCE(MAX(i.tamper_risk_score), 0) AS max_tamper,
                   COALESCE(MAX(c.risk_score), 0) AS max_claim_risk
            FROM invoice i
            JOIN expense_claim c ON i.claim_id = c.id
            JOIN app_user u ON c.user_id = u.id
            WHERE c.status <> 'CANCELLED'
              AND i.effective_seller_name IS NOT NULL
              AND TRIM(i.effective_seller_name) <> ''
              AND (:deptId IS NULL OR u.department_id = :deptId)
            GROUP BY c.user_id, TRIM(i.effective_seller_name)
            ORDER BY inv_cnt DESC, total_amt DESC
            LIMIT 120
            """, nativeQuery = true)
    List<Object[]> aggregateEmployeeSellerEdges(Long deptId);

    @Query(value = """
            SELECT c.claim_no,
                   TRIM(i.effective_seller_name) AS seller_name,
                   i.tamper_risk_score,
                   i.tamper_notes
            FROM invoice i
            JOIN expense_claim c ON i.claim_id = c.id
            JOIN app_user u ON c.user_id = u.id
            WHERE c.status <> 'CANCELLED'
              AND i.tamper_risk_score >= 50
              AND i.effective_seller_name IS NOT NULL
              AND TRIM(i.effective_seller_name) <> ''
              AND (:deptId IS NULL OR u.department_id = :deptId)
            ORDER BY i.tamper_risk_score DESC, i.id DESC
            LIMIT 12
            """, nativeQuery = true)
    List<Object[]> findHighTamperAlertsScoped(Long deptId);
}

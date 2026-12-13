package com.hebao.claim;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.util.Collection;
import java.util.List;

public interface RiskHitRepository extends JpaRepository<RiskHitRecord, Long> {

    List<RiskHitRecord> findByClaimId(Long claimId);

    List<RiskHitRecord> findByClaimIdIn(Collection<Long> claimIds);

    @Modifying
    @Query("delete from RiskHitRecord r where r.claimId = :claimId")
    void deleteByClaimId(Long claimId);

    @Query("select r.ruleCode, count(r) from RiskHitRecord r group by r.ruleCode order by r.ruleCode asc")
    List<Object[]> countByRuleCode();

    @Query("select r.ruleCode, r.level, count(r) from RiskHitRecord r group by r.ruleCode, r.level order by r.ruleCode asc")
    List<Object[]> countByRuleCodeAndLevel();

    @Query(value = """
            SELECT r.rule_code, COUNT(*) AS cnt
            FROM risk_hit r
            JOIN expense_claim c ON r.claim_id = c.id
            JOIN app_user u ON c.user_id = u.id
            WHERE (:deptId IS NULL OR u.department_id = :deptId)
            GROUP BY r.rule_code
            ORDER BY r.rule_code ASC
            """, nativeQuery = true)
    List<Object[]> countByRuleCodeScoped(Long deptId);
}

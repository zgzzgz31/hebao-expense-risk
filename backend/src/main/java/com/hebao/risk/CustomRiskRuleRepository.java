package com.hebao.risk;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface CustomRiskRuleRepository extends JpaRepository<CustomRiskRule, Long> {

    List<CustomRiskRule> findByEnabledTrueOrderByRuleCodeAsc();

    List<CustomRiskRule> findAllByOrderByRuleCodeAsc();

    Optional<CustomRiskRule> findByRuleCode(String ruleCode);
}

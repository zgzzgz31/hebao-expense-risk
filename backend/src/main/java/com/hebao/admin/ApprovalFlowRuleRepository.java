package com.hebao.admin;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ApprovalFlowRuleRepository extends JpaRepository<ApprovalFlowRule, Long> {

    List<ApprovalFlowRule> findByEnabledTrueOrderByPriorityAscIdAsc();

    List<ApprovalFlowRule> findAllByOrderByPriorityAscIdAsc();
}

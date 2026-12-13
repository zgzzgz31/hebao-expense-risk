package com.hebao.admin;

import com.hebao.claim.ClaimItem;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.List;

/**
 * 动态审批流模板匹配服务：单笔按优先级短路匹配；多明细差旅单先按单明细优先级短路命中，再跨明细聚合最高管控策略。
 */
@Service
public class ApprovalFlowService {

    private final ApprovalFlowRuleRepository repository;

    public ApprovalFlowService(ApprovalFlowRuleRepository repository) {
        this.repository = repository;
    }

    public MatchedFlow match(Long departmentId, Long expenseTypeId, BigDecimal claimAmount) {
        List<ApprovalFlowRule> rules = repository.findByEnabledTrueOrderByPriorityAscIdAsc();
        ApprovalFlowRule matched = matchFirst(rules, departmentId, expenseTypeId, claimAmount, claimAmount);
        if (matched != null) {
            return new MatchedFlow(matched.getName(), matched.isRequireDirector(), matched.isRequireFinanceReview());
        }
        return new MatchedFlow("默认直属审批", false, false);
    }

    public MatchedFlow matchForClaim(
            Long departmentId,
            Long primaryExpenseTypeId,
            BigDecimal claimAmount,
            List<ClaimItem> items
    ) {
        if (items == null || items.size() <= 1) {
            return match(departmentId, primaryExpenseTypeId, claimAmount);
        }
        List<ApprovalFlowRule> rules = repository.findByEnabledTrueOrderByPriorityAscIdAsc();
        ApprovalFlowRule winningRule = null;
        boolean requireDirector = false;
        boolean requireFinance = false;

        for (ClaimItem item : items) {
            ApprovalFlowRule itemRule = matchFirst(
                    rules,
                    departmentId,
                    item.getExpenseTypeId(),
                    item.getAmount(),
                    claimAmount
            );
            if (itemRule == null) {
                continue;
            }
            boolean raisesControl = (itemRule.isRequireFinanceReview() && !requireFinance)
                    || (itemRule.isRequireDirector() && !requireDirector);
            if (winningRule == null
                    || raisesControl
                    || (controlRank(itemRule) == controlRank(winningRule) && itemRule.getPriority() < winningRule.getPriority())) {
                winningRule = itemRule;
            }
            requireDirector |= itemRule.isRequireDirector();
            requireFinance |= itemRule.isRequireFinanceReview();
        }
        if (winningRule == null) {
            return new MatchedFlow("默认直属审批", false, false);
        }
        return new MatchedFlow(winningRule.getName(), requireDirector, requireFinance);
    }

    private static ApprovalFlowRule matchFirst(
            List<ApprovalFlowRule> orderedRules,
            Long departmentId,
            Long expenseTypeId,
            BigDecimal itemAmount,
            BigDecimal claimAmount
    ) {
        for (ApprovalFlowRule rule : orderedRules) {
            BigDecimal amountToCheck = rule.getExpenseTypeId() == null ? claimAmount : itemAmount;
            if (rule.matches(departmentId, expenseTypeId, amountToCheck)) {
                return rule;
            }
        }
        return null;
    }

    private static int controlRank(ApprovalFlowRule rule) {
        return (rule.isRequireFinanceReview() ? 2 : 0) + (rule.isRequireDirector() ? 1 : 0);
    }

    public record MatchedFlow(String flowName, boolean requireDirector, boolean requireFinanceReview) {
    }
}

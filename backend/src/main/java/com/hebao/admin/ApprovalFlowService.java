package com.hebao.admin;

import com.hebao.claim.ClaimItem;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.List;

/**
 * 动态审批流模板匹配服务，支持单笔及多明细差旅单全类目最高管控策略匹配。
 */
@Service
public class ApprovalFlowService {

    private final ApprovalFlowRuleRepository repository;

    public ApprovalFlowService(ApprovalFlowRuleRepository repository) {
        this.repository = repository;
    }

    public MatchedFlow match(Long departmentId, Long expenseTypeId, BigDecimal claimAmount) {
        List<ApprovalFlowRule> rules = repository.findByEnabledTrueOrderByPriorityAscIdAsc();
        for (ApprovalFlowRule rule : rules) {
            if (rule.matches(departmentId, expenseTypeId, claimAmount)) {
                return new MatchedFlow(rule.getName(), rule.isRequireDirector(), rule.isRequireFinanceReview());
            }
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
        String primaryMatchedName = null;
        boolean requireDirector = false;
        boolean requireFinance = false;

        for (ApprovalFlowRule rule : rules) {
            boolean matched = rule.matches(departmentId, primaryExpenseTypeId, claimAmount);
            if (!matched) {
                for (ClaimItem item : items) {
                    BigDecimal amountToCheck = rule.getExpenseTypeId() == null ? claimAmount : item.getAmount();
                    if (rule.matches(departmentId, item.getExpenseTypeId(), amountToCheck)) {
                        matched = true;
                        break;
                    }
                }
            }
            if (matched) {
                if (primaryMatchedName == null || (rule.isRequireFinanceReview() && !requireFinance)
                        || (rule.isRequireDirector() && !requireDirector)) {
                    if (primaryMatchedName == null) {
                        primaryMatchedName = rule.getName();
                    } else if ((rule.isRequireFinanceReview() || rule.isRequireDirector())
                            && !(requireFinance && requireDirector)) {
                        primaryMatchedName = rule.getName();
                    }
                }
                requireDirector |= rule.isRequireDirector();
                requireFinance |= rule.isRequireFinanceReview();
            }
        }
        if (primaryMatchedName == null) {
            return new MatchedFlow("默认直属审批", false, false);
        }
        return new MatchedFlow(primaryMatchedName, requireDirector, requireFinance);
    }

    public record MatchedFlow(String flowName, boolean requireDirector, boolean requireFinanceReview) {
    }
}

package com.hebao.admin;

import com.hebao.claim.ExpenseClaim;
import com.hebao.user.AppUserRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 部门月度预算行级悲观锁（FOR UPDATE）冻结、核销与释放服务，支持跨月自动继承额度初始化。
 */
@Service
public class DepartmentBudgetService {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final BigDecimal DEFAULT_MONTHLY_LIMIT = new BigDecimal("50000.00");

    private final DepartmentBudgetRepository budgetRepository;
    private final DepartmentRepository departmentRepository;
    private final AppUserRepository appUserRepository;
    private final TransactionTemplate newTxTemplate;

    public DepartmentBudgetService(
            DepartmentBudgetRepository budgetRepository,
            DepartmentRepository departmentRepository,
            AppUserRepository appUserRepository,
            PlatformTransactionManager transactionManager
    ) {
        this.budgetRepository = budgetRepository;
        this.departmentRepository = departmentRepository;
        this.appUserRepository = appUserRepository;
        this.newTxTemplate = new TransactionTemplate(transactionManager);
        this.newTxTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Transactional
    public boolean freezeForClaim(ExpenseClaim claim, Long departmentId) {
        if (claim == null || departmentId == null) {
            return false;
        }
        String month = claim.getBudgetMonth() != null ? claim.getBudgetMonth() : YearMonth.now(SHANGHAI).toString();
        // 先在无间隙锁状态下确保当月预算行已由独立事务落库提交，避免外层 FOR UPDATE 间隙锁阻塞自身 REQUIRES_NEW 插入
        ensureDepartmentMonthInitialized(departmentId, month);
        DepartmentBudget budget = budgetRepository.lockByDepartmentIdAndBudgetMonth(departmentId, month)
                .orElse(null);
        if (budget == null) {
            claim.updateBudgetState(month, ExpenseClaim.BUDGET_NONE);
            return false;
        }
        boolean exceeded = budget.freeze(claim.getClaimAmount());
        budgetRepository.save(budget);
        claim.updateBudgetState(month, ExpenseClaim.BUDGET_FROZEN);
        return exceeded;
    }

    @Transactional
    public void consumeForClaim(ExpenseClaim claim) {
        if (claim == null || !ExpenseClaim.BUDGET_FROZEN.equals(claim.getBudgetState())) {
            return;
        }
        Long deptId = resolveDepartmentId(claim.getUserId());
        if (deptId == null || claim.getBudgetMonth() == null) {
            return;
        }
        budgetRepository.lockByDepartmentIdAndBudgetMonth(deptId, claim.getBudgetMonth())
                .ifPresent(budget -> {
                    budget.consumeFromFrozen(claim.getClaimAmount());
                    budgetRepository.save(budget);
                });
        claim.updateBudgetState(claim.getBudgetMonth(), ExpenseClaim.BUDGET_CONSUMED);
    }

    @Transactional
    public void releaseForClaim(ExpenseClaim claim) {
        if (claim == null || !ExpenseClaim.BUDGET_FROZEN.equals(claim.getBudgetState())) {
            return;
        }
        Long deptId = resolveDepartmentId(claim.getUserId());
        if (deptId == null || claim.getBudgetMonth() == null) {
            return;
        }
        budgetRepository.lockByDepartmentIdAndBudgetMonth(deptId, claim.getBudgetMonth())
                .ifPresent(budget -> {
                    budget.releaseFrozen(claim.getClaimAmount());
                    budgetRepository.save(budget);
                });
        claim.updateBudgetState(claim.getBudgetMonth(), ExpenseClaim.BUDGET_RELEASED);
    }

    public boolean isOverBudget(Long userId, String month) {
        Long deptId = resolveDepartmentId(userId);
        if (deptId == null || month == null) {
            return false;
        }
        return budgetRepository.findByDepartmentIdAndBudgetMonth(deptId, month)
                .map(b -> b.availableAmount().compareTo(BigDecimal.ZERO) < 0)
                .orElse(false);
    }

    public void ensureAllDepartmentsInitialized(String month) {
        if (month == null || month.isBlank()) {
            return;
        }
        List<Department> allDepts = departmentRepository.findAll();
        if (allDepts.isEmpty()) {
            return;
        }
        Set<Long> existingDeptIds = new HashSet<>();
        budgetRepository.findByBudgetMonthOrderByDepartmentIdAsc(month)
                .forEach(b -> existingDeptIds.add(b.getDepartmentId()));
        for (Department dept : allDepts) {
            if (!existingDeptIds.contains(dept.getId())) {
                ensureDepartmentMonthInitialized(dept.getId(), month);
            }
        }
    }

    public void ensureDepartmentMonthInitialized(Long departmentId, String month) {
        if (departmentId == null || month == null || month.isBlank()) {
            return;
        }
        if (budgetRepository.findByDepartmentIdAndBudgetMonth(departmentId, month).isPresent()) {
            return;
        }
        try {
            newTxTemplate.executeWithoutResult(status -> {
                if (budgetRepository.findByDepartmentIdAndBudgetMonth(departmentId, month).isEmpty()) {
                    BigDecimal inheritedLimit = budgetRepository
                            .findTopByDepartmentIdOrderByBudgetMonthDesc(departmentId)
                            .map(DepartmentBudget::getMonthlyLimit)
                            .orElseGet(() -> defaultLimitForDept(departmentId));
                    budgetRepository.save(DepartmentBudget.create(departmentId, month, inheritedLimit));
                }
            });
        } catch (DataIntegrityViolationException ignored) {
            // 并发初始化同一 (department_id, budget_month) 唯一键冲突时静默忽略
        }
    }

    private static BigDecimal defaultLimitForDept(Long deptId) {
        if (deptId == null) {
            return DEFAULT_MONTHLY_LIMIT;
        }
        return switch (deptId.intValue()) {
            case 1 -> new BigDecimal("50000.00");
            case 2 -> new BigDecimal("30000.00");
            case 3 -> new BigDecimal("80000.00");
            default -> DEFAULT_MONTHLY_LIMIT;
        };
    }

    private Long resolveDepartmentId(Long userId) {
        if (userId == null) {
            return null;
        }
        return appUserRepository.findById(userId).map(u -> u.getDepartmentId()).orElse(null);
    }
}

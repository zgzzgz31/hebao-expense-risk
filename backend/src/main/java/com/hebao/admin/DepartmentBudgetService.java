package com.hebao.admin;

import com.hebao.claim.ExpenseClaim;
import com.hebao.user.AppUserRepository;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 部门月度预算行级悲观锁（FOR UPDATE）冻结、核销与释放服务：
 * - 启动与每小时自动预热当月与次月预算行；
 * - 标量 exists + 单锁序列化初始化，杜绝 Hibernate 一级缓存旧 @Version 并发 409、InnoDB S->X 锁升级死锁及 REQUIRES_NEW 连接池自死锁。
 */
@Service
public class DepartmentBudgetService {

    private static final Logger log = LoggerFactory.getLogger(DepartmentBudgetService.class);
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final BigDecimal DEFAULT_MONTHLY_LIMIT = new BigDecimal("50000.00");

    private final DepartmentBudgetRepository budgetRepository;
    private final DepartmentRepository departmentRepository;
    private final AppUserRepository appUserRepository;
    private final TransactionTemplate requiredTxTemplate;
    private final ConcurrentHashMap<String, Object> monthInitLocks = new ConcurrentHashMap<>();

    public DepartmentBudgetService(
            DepartmentBudgetRepository budgetRepository,
            DepartmentRepository departmentRepository,
            AppUserRepository appUserRepository,
            PlatformTransactionManager transactionManager
    ) {
        this.budgetRepository = budgetRepository;
        this.departmentRepository = departmentRepository;
        this.appUserRepository = appUserRepository;
        this.requiredTxTemplate = new TransactionTemplate(transactionManager);
        this.requiredTxTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
    }

    @PostConstruct
    @Scheduled(cron = "0 5 * * * *")
    public void prewarmCurrentAndNextMonthBudgets() {
        try {
            YearMonth current = YearMonth.now(SHANGHAI);
            ensureAllDepartmentsInitialized(current.toString());
            ensureAllDepartmentsInitialized(current.plusMonths(1).toString());
        } catch (Exception exception) {
            log.debug("预热当月及次月部门预算跳过: {}", exception.getMessage());
        }
    }

    public boolean freezeForClaim(ExpenseClaim claim, Long departmentId) {
        if (claim == null || departmentId == null) {
            return false;
        }
        String month = claim.getBudgetMonth() != null ? claim.getBudgetMonth() : YearMonth.now(SHANGHAI).toString();
        // 若外层尚未开启事务，则在进入主事务前串行初始化并提交当月预算行（零连接池嵌套与 InnoDB S->X 死锁）
        ensureDepartmentMonthInitialized(departmentId, month);
        Boolean exceeded = requiredTxTemplate.execute(status -> {
            DepartmentBudget budget = budgetRepository.lockByDepartmentIdAndBudgetMonth(departmentId, month)
                    .orElse(null);
            if (budget == null) {
                claim.updateBudgetState(month, ExpenseClaim.BUDGET_NONE);
                return false;
            }
            boolean isOver = budget.freeze(claim.getClaimAmount());
            budgetRepository.save(budget);
            claim.updateBudgetState(month, ExpenseClaim.BUDGET_FROZEN);
            return isOver;
        });
        return Boolean.TRUE.equals(exceeded);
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
        // 热路径：标量 exists 不污染 Hibernate 一级缓存，不持锁
        if (budgetRepository.existsByDepartmentIdAndBudgetMonth(departmentId, month)) {
            return;
        }
        // 若当前已在业务事务内，直接同事务 INSERT IGNORE（绝不嵌套 REQUIRES_NEW）
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            insertIgnoreMonthIfMissing(departmentId, month);
            return;
        }
        // 冷启动跨月初始化：按 (deptId:month) 串行化提交，避免并发 INSERT IGNORE 产生 S->X 锁升级死锁
        Object lock = monthInitLocks.computeIfAbsent(departmentId + ":" + month, ignored -> new Object());
        synchronized (lock) {
            if (budgetRepository.existsByDepartmentIdAndBudgetMonth(departmentId, month)) {
                return;
            }
            requiredTxTemplate.executeWithoutResult(status -> insertIgnoreMonthIfMissing(departmentId, month));
        }
    }

    private void insertIgnoreMonthIfMissing(Long departmentId, String month) {
        if (budgetRepository.existsByDepartmentIdAndBudgetMonth(departmentId, month)) {
            return;
        }
        // 在父表 department 行上加排他锁（严格顺序 department -> department_budget），
        // 彻底杜绝同事务内多并发冷月 INSERT IGNORE 引发的 InnoDB S->X 锁升级死锁及多副本竞态。
        departmentRepository.lockIdForUpdate(departmentId);
        if (budgetRepository.existsByDepartmentIdAndBudgetMonth(departmentId, month)) {
            return;
        }
        BigDecimal inheritedLimit = budgetRepository
                .findTopByDepartmentIdOrderByBudgetMonthDesc(departmentId)
                .map(DepartmentBudget::getMonthlyLimit)
                .orElseGet(() -> defaultLimitForDept(departmentId));
        budgetRepository.insertIgnoreMonthBudget(departmentId, month, inheritedLimit);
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

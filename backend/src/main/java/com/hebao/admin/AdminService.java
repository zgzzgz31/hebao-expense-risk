package com.hebao.admin;

import com.hebao.auth.JwtService;
import com.hebao.claim.ExpenseClaimRepository;
import com.hebao.claim.ExpenseType;
import com.hebao.claim.ExpenseTypeRepository;
import com.hebao.claim.RiskHitRepository;
import com.hebao.claim.RuleSetting;
import com.hebao.claim.RuleSettingRepository;
import com.hebao.claim.SystemSetting;
import com.hebao.claim.SystemSettingRepository;
import com.hebao.common.BusinessException;
import com.hebao.common.ConfigCacheService;
import com.hebao.common.RedisRateLimiter;
import com.hebao.common.TraceIdFilter;
import com.hebao.config.RabbitConfig;
import com.hebao.notify.SseNotificationHub;
import com.hebao.outbox.OutboxEvent;
import com.hebao.outbox.OutboxRelayService;
import com.hebao.risk.AiAssistantService;
import com.hebao.risk.CustomRiskRule;
import com.hebao.risk.CustomRiskRuleRepository;
import com.hebao.risk.DynamicSpelRuleEvaluator;
import com.hebao.risk.RiskLevel;
import com.hebao.user.AppUser;
import com.hebao.user.AppUserRepository;
import com.hebao.user.CurrentUser;
import com.hebao.user.Role;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

@Service
public class AdminService {

    private static final Logger log = LoggerFactory.getLogger(AdminService.class);
    private static final Set<String> LOCKED_RULES = Set.of("R001", "R002", "R003", "R006");
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    private final CurrentUser currentUser;
    private final AppUserRepository appUserRepository;
    private final DepartmentRepository departmentRepository;
    private final DepartmentBudgetRepository departmentBudgetRepository;
    private final ExpenseTypeRepository expenseTypeRepository;
    private final SystemSettingRepository systemSettingRepository;
    private final RuleSettingRepository ruleSettingRepository;
    private final ExpenseClaimRepository expenseClaimRepository;
    private final RiskHitRepository riskHitRepository;
    private final PasswordEncoder passwordEncoder;
    private final ConfigCacheService configCacheService;
    private final SystemAuditLogRepository systemAuditLogRepository;
    private final AmqpAdmin amqpAdmin;
    private final CustomRiskRuleRepository customRiskRuleRepository;
    private final DynamicSpelRuleEvaluator spelEvaluator;
    private final ApprovalFlowRuleRepository approvalFlowRuleRepository;
    private final OutboxRelayService outboxRelayService;
    private final DlqManagementService dlqManagementService;
    private final AiAssistantService aiAssistantService;
    private final DemoDataSeederService demoDataSeederService;
    private final JwtService jwtService;
    private final DepartmentBudgetService departmentBudgetService;
    private final DashboardService dashboardService;
    private final SseNotificationHub sseNotificationHub;
    private final RedisRateLimiter rateLimiter;

    public AdminService(
            CurrentUser currentUser,
            AppUserRepository appUserRepository,
            DepartmentRepository departmentRepository,
            DepartmentBudgetRepository departmentBudgetRepository,
            ExpenseTypeRepository expenseTypeRepository,
            SystemSettingRepository systemSettingRepository,
            RuleSettingRepository ruleSettingRepository,
            ExpenseClaimRepository expenseClaimRepository,
            RiskHitRepository riskHitRepository,
            PasswordEncoder passwordEncoder,
            ConfigCacheService configCacheService,
            SystemAuditLogRepository systemAuditLogRepository,
            AmqpAdmin amqpAdmin,
            CustomRiskRuleRepository customRiskRuleRepository,
            DynamicSpelRuleEvaluator spelEvaluator,
            ApprovalFlowRuleRepository approvalFlowRuleRepository,
            OutboxRelayService outboxRelayService,
            DlqManagementService dlqManagementService,
            AiAssistantService aiAssistantService,
            DemoDataSeederService demoDataSeederService,
            JwtService jwtService,
            DepartmentBudgetService departmentBudgetService,
            DashboardService dashboardService,
            SseNotificationHub sseNotificationHub,
            RedisRateLimiter rateLimiter
    ) {
        this.currentUser = currentUser;
        this.appUserRepository = appUserRepository;
        this.departmentRepository = departmentRepository;
        this.departmentBudgetRepository = departmentBudgetRepository;
        this.expenseTypeRepository = expenseTypeRepository;
        this.systemSettingRepository = systemSettingRepository;
        this.ruleSettingRepository = ruleSettingRepository;
        this.expenseClaimRepository = expenseClaimRepository;
        this.riskHitRepository = riskHitRepository;
        this.passwordEncoder = passwordEncoder;
        this.configCacheService = configCacheService;
        this.systemAuditLogRepository = systemAuditLogRepository;
        this.amqpAdmin = amqpAdmin;
        this.customRiskRuleRepository = customRiskRuleRepository;
        this.spelEvaluator = spelEvaluator;
        this.approvalFlowRuleRepository = approvalFlowRuleRepository;
        this.outboxRelayService = outboxRelayService;
        this.dlqManagementService = dlqManagementService;
        this.aiAssistantService = aiAssistantService;
        this.demoDataSeederService = demoDataSeederService;
        this.jwtService = jwtService;
        this.departmentBudgetService = departmentBudgetService;
        this.dashboardService = dashboardService;
        this.sseNotificationHub = sseNotificationHub;
        this.rateLimiter = rateLimiter;
    }

    public List<ExpenseView> expenseTypes() {
        requireAdmin();
        return expenseTypeRepository.findAll().stream()
                .map(type -> new ExpenseView(type.getId(), type.getName(), type.getLimitAmount(), type.isEnabled()))
                .toList();
    }

    public List<UserView> users() {
        requireAdmin();
        List<AppUser> allUsers = appUserRepository.findAll();
        Map<Long, String> deptNames = new HashMap<>();
        departmentRepository.findAll().forEach(dept -> deptNames.put(dept.getId(), dept.getName()));
        Map<Long, String> userNames = new HashMap<>();
        allUsers.forEach(u -> userNames.put(u.getId(), u.getDisplayName()));

        return allUsers.stream()
                .map(user -> new UserView(
                        user.getId(),
                        user.getUsername(),
                        user.getDisplayName(),
                        user.getRole().name(),
                        user.getDepartmentId(),
                        deptNames.getOrDefault(user.getDepartmentId(), ""),
                        user.getManagerId(),
                        user.getManagerId() == null ? null : userNames.get(user.getManagerId()),
                        user.isEnabled()
                ))
                .toList();
    }

    public List<DepartmentView> departments() {
        requireAdmin();
        return departmentRepository.findAll().stream()
                .map(item -> new DepartmentView(item.getId(), item.getName()))
                .toList();
    }

    @Transactional
    public UserView createUser(CreateUser request) {
        AppUser admin = requireAdmin();
        if (request.username() == null || request.username().isBlank()
                || request.displayName() == null || request.displayName().isBlank()
                || request.role() == null || request.departmentId() == null) {
            throw new BusinessException(400, "请完整填写用户名、姓名、角色和部门");
        }
        String username = request.username().trim();
        if (appUserRepository.findByUsername(username).isPresent()) {
            throw new BusinessException(400, "用户名已存在");
        }
        if (!departmentRepository.existsById(request.departmentId())) {
            throw new BusinessException(400, "所属部门不存在");
        }
        if (request.role() == Role.EMPLOYEE && request.managerId() == null) {
            throw new BusinessException(400, "员工必须指定主管");
        }
        Long managerId = (request.role() == Role.FINANCE || request.role() == Role.ADMIN) ? null : request.managerId();
        if (managerId != null) {
            AppUser manager = appUserRepository.findById(managerId)
                    .orElseThrow(() -> new BusinessException(400, "指定的直属主管不存在"));
            if (manager.getRole() != Role.MANAGER || !manager.isEnabled()) {
                throw new BusinessException(400, "直属主管必须是启用状态的主管/总监角色");
            }
        }
        AppUser saved = appUserRepository.save(AppUser.create(
                username,
                passwordEncoder.encode("Test123456"),
                request.displayName().trim(),
                request.role(),
                request.departmentId(),
                managerId
        ));
        recordAudit(
                admin,
                "USER",
                "CREATE_USER",
                saved.getUsername(),
                "创建账号 " + saved.getUsername() + " (" + saved.getRole() + ")",
                null,
                Map.of("username", saved.getUsername(), "role", saved.getRole().name(), "departmentId", saved.getDepartmentId())
        );
        String deptName = departmentRepository.findById(saved.getDepartmentId()).map(Department::getName).orElse("");
        String managerName = saved.getManagerId() == null
                ? null
                : appUserRepository.findById(saved.getManagerId()).map(AppUser::getDisplayName).orElse(null);
        return new UserView(
                saved.getId(),
                saved.getUsername(),
                saved.getDisplayName(),
                saved.getRole().name(),
                saved.getDepartmentId(),
                deptName,
                saved.getManagerId(),
                managerName,
                saved.isEnabled()
        );
    }

    @Transactional
    public void updateUserStatus(Long userId, boolean enabled) {
        AppUser admin = requireAdmin();
        if (admin.getId().equals(userId) && !enabled) {
            throw new BusinessException(400, "不能停用当前登录的管理员账号");
        }
        AppUser target = appUserRepository.findById(userId)
                .orElseThrow(() -> new BusinessException(404, "账号不存在"));
        boolean before = target.isEnabled();
        target.setEnabled(enabled);
        target.incrementTokenVersion();
        appUserRepository.save(target);
        jwtService.syncUserAuthState(target);
        if (!enabled) {
            sseNotificationHub.disconnectUser(target.getId());
        }
        recordAudit(
                admin,
                "USER",
                "UPDATE_USER_STATUS",
                target.getUsername(),
                (enabled ? "启用" : "停用") + "账号 " + target.getUsername(),
                Map.of("enabled", before),
                Map.of("enabled", enabled)
        );
    }

    @Transactional
    public void resetPassword(Long userId) {
        AppUser admin = requireAdmin();
        AppUser target = appUserRepository.findById(userId)
                .orElseThrow(() -> new BusinessException(404, "账号不存在"));
        target.updatePassword(passwordEncoder.encode("Test123456"));
        target.incrementTokenVersion();
        appUserRepository.save(target);
        jwtService.syncUserAuthState(target);
        sseNotificationHub.disconnectUser(target.getId());
        recordAudit(
                admin,
                "USER",
                "RESET_PASSWORD",
                target.getUsername(),
                "重置账号 " + target.getUsername() + " 密码为初始密码",
                null,
                Map.of("reset", true)
        );
    }

    @Transactional
    public ExpenseView createExpenseType(String name, BigDecimal limitAmount, boolean enabled) {
        AppUser admin = requireAdmin();
        if (name == null || name.isBlank() || limitAmount == null || limitAmount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BusinessException(400, "费用类型名称不能为空且限额需大于 0");
        }
        ExpenseType created = new ExpenseType();
        created.update(name.trim(), limitAmount, enabled);
        ExpenseType saved = expenseTypeRepository.save(created);
        configCacheService.evictExpenseTypes();
        recordAudit(
                admin,
                "EXPENSE_TYPE",
                "CREATE_EXPENSE_TYPE",
                String.valueOf(saved.getId()),
                "新增费用类型 " + saved.getName(),
                null,
                Map.of("name", saved.getName(), "limitAmount", saved.getLimitAmount(), "enabled", saved.isEnabled())
        );
        return new ExpenseView(saved.getId(), saved.getName(), saved.getLimitAmount(), saved.isEnabled());
    }

    @Transactional
    public void updateExpenseType(Long id, String name, BigDecimal limitAmount, boolean enabled) {
        AppUser admin = requireAdmin();
        if (name == null || name.isBlank() || limitAmount == null || limitAmount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BusinessException(400, "费用类型名称不能为空且限额需大于 0");
        }
        ExpenseType type = expenseTypeRepository.findById(id)
                .orElseThrow(() -> new BusinessException(404, "费用类型不存在"));
        Map<String, Object> before = Map.of("name", type.getName(), "limitAmount", type.getLimitAmount(), "enabled", type.isEnabled());
        type.update(name.trim(), limitAmount, enabled);
        expenseTypeRepository.save(type);
        configCacheService.evictExpenseTypes();
        recordAudit(
                admin,
                "EXPENSE_TYPE",
                "UPDATE_EXPENSE_TYPE",
                String.valueOf(id),
                "更新费用类型 " + type.getName(),
                before,
                Map.of("name", type.getName(), "limitAmount", type.getLimitAmount(), "enabled", type.isEnabled())
        );
    }

    public CompanyView company() {
        requireAdmin();
        SystemSetting setting = systemSettingRepository.findById(1).orElseThrow();
        return new CompanyView(setting.getCompanyName(), setting.getBuyerName(), setting.getBuyerTaxNo());
    }

    @Transactional
    public void updateCompany(String companyName, String buyerName, String buyerTaxNo) {
        AppUser admin = requireAdmin();
        if (companyName == null || companyName.isBlank() || buyerName == null || buyerName.isBlank() || buyerTaxNo == null || buyerTaxNo.isBlank()) {
            throw new BusinessException(400, "公司名称、报销抬头与税号均不能为空");
        }
        SystemSetting setting = systemSettingRepository.findById(1).orElseThrow();
        Map<String, Object> before = Map.of(
                "companyName", setting.getCompanyName(),
                "buyerName", setting.getBuyerName(),
                "buyerTaxNo", setting.getBuyerTaxNo()
        );
        setting.update(companyName.trim(), buyerName.trim(), buyerTaxNo.trim());
        systemSettingRepository.save(setting);
        configCacheService.evictSystemSetting();
        recordAudit(
                admin,
                "COMPANY",
                "UPDATE_COMPANY",
                "1",
                "更新企业抬头配置：" + setting.getBuyerName(),
                before,
                Map.of(
                        "companyName", setting.getCompanyName(),
                        "buyerName", setting.getBuyerName(),
                        "buyerTaxNo", setting.getBuyerTaxNo()
                )
        );
    }

    public List<RuleView> rules() {
        requireAdmin();
        return ruleSettingRepository.findAll().stream().map(this::ruleView).toList();
    }

    @Transactional
    public void updateRule(
            String code,
            BigDecimal manualRatio,
            Integer serialDays,
            Integer frequentDays,
            Integer frequentCount,
            BigDecimal largeAmount,
            Integer maxInvoiceAgeDays,
            Boolean enabled
    ) {
        AppUser admin = requireAdmin();
        RuleSetting rule = ruleSettingRepository.findById(code)
                .orElseThrow(() -> new BusinessException(404, "规则不存在"));
        if (LOCKED_RULES.contains(code) && Boolean.FALSE.equals(enabled)) {
            throw new BusinessException(400, "重复报销、购方抬头、缺票与票面要素完整性规则不能关闭");
        }
        Map<String, Object> before = ruleSnapshot(rule);
        rule.update(manualRatio, serialDays, frequentDays, frequentCount, largeAmount, maxInvoiceAgeDays, enabled);
        ruleSettingRepository.save(rule);
        configCacheService.evictRuleSettings();
        recordAudit(
                admin,
                "RULE",
                "UPDATE_RULE",
                code,
                "更新风控规则 " + code,
                before,
                ruleSnapshot(rule)
        );
    }

    public List<CustomRuleView> customRules() {
        requireAdmin();
        return customRiskRuleRepository.findAllByOrderByRuleCodeAsc().stream()
                .map(this::toCustomRuleView)
                .toList();
    }

    @Transactional
    public CustomRuleView createCustomRule(CustomRuleInput input) {
        AppUser admin = requireAdmin();
        String code = input.ruleCode().trim().toUpperCase();
        if (customRiskRuleRepository.findByRuleCode(code).isPresent()) {
            throw new BusinessException(400, "动态规则编码已存在: " + code);
        }
        validateSpelAndLevel(input.expression(), input.riskLevel());
        CustomRiskRule saved = customRiskRuleRepository.save(CustomRiskRule.create(
                code,
                input.name().trim(),
                input.expression().trim(),
                input.riskLevel().trim().toUpperCase(),
                input.messageTemplate().trim(),
                input.scoreWeight(),
                input.enabled()
        ));
        spelEvaluator.evictCompiledCache();
        recordAudit(admin, "CUSTOM_RULE", "CREATE_CUSTOM_RULE", code, "新增动态规则 " + code, null,
                Map.of("expression", saved.getExpression(), "riskLevel", saved.getRiskLevel()));
        return toCustomRuleView(saved);
    }

    @Transactional
    public CustomRuleView updateCustomRule(Long id, CustomRuleInput input) {
        AppUser admin = requireAdmin();
        CustomRiskRule rule = customRiskRuleRepository.findById(id)
                .orElseThrow(() -> new BusinessException(404, "动态规则不存在"));
        validateSpelAndLevel(input.expression(), input.riskLevel());
        Map<String, Object> before = Map.of("expression", rule.getExpression(), "enabled", rule.isEnabled());
        rule.update(
                input.name().trim(),
                input.expression().trim(),
                input.riskLevel().trim().toUpperCase(),
                input.messageTemplate().trim(),
                input.scoreWeight(),
                input.enabled()
        );
        CustomRiskRule saved = customRiskRuleRepository.save(rule);
        spelEvaluator.evictCompiledCache();
        recordAudit(admin, "CUSTOM_RULE", "UPDATE_CUSTOM_RULE", saved.getRuleCode(), "更新动态规则 " + saved.getRuleCode(),
                before, Map.of("expression", saved.getExpression(), "enabled", saved.isEnabled()));
        return toCustomRuleView(saved);
    }

    @Transactional
    public void deleteCustomRule(Long id) {
        AppUser admin = requireAdmin();
        CustomRiskRule rule = customRiskRuleRepository.findById(id)
                .orElseThrow(() -> new BusinessException(404, "动态规则不存在"));
        customRiskRuleRepository.delete(rule);
        spelEvaluator.evictCompiledCache();
        recordAudit(admin, "CUSTOM_RULE", "DELETE_CUSTOM_RULE", rule.getRuleCode(), "删除动态规则 " + rule.getRuleCode(),
                Map.of("expression", rule.getExpression()), null);
    }

    public boolean testCustomRule(CustomRuleTestInput input) {
        requireAdmin();
        DynamicSpelRuleEvaluator.DynamicRuleFacts facts = new DynamicSpelRuleEvaluator.DynamicRuleFacts(
                input.claimAmount() == null ? new BigDecimal("100.00") : input.claimAmount(),
                input.expenseTypeName() == null ? "餐饮" : input.expenseTypeName(),
                input.reason() == null ? "" : input.reason(),
                input.invoiceCount() <= 0 ? 1 : input.invoiceCount(),
                input.maxInvoiceTotal() == null ? new BigDecimal("100.00") : input.maxInvoiceTotal(),
                input.sellerNames() == null ? "" : input.sellerNames(),
                input.riskScore()
        );
        return spelEvaluator.dryRun(input.expression(), facts);
    }

    public AiAssistantService.GeneratedSpelRule aiGenerateCustomRule(String prompt) {
        AppUser admin = requireAdmin();
        rateLimiter.checkLimit("rate:ai:rule-gen:" + admin.getId(), 10, 60);
        return aiAssistantService.generateSpelRule(prompt);
    }

    public AiAssistantService.MonthlyReportView aiMonthlyReport() {
        AppUser admin = requireAdmin();
        rateLimiter.checkLimit("rate:ai:report:" + admin.getId(), 5, 60);
        return aiAssistantService.generateMonthlyReport(stats());
    }

    public DemoDataSeederService.SeedResult seedDemoData() {
        AppUser admin = requireAdmin();
        DemoDataSeederService.SeedResult result = demoDataSeederService.seedAll();
        dashboardService.evictDashboardCache();
        recordAudit(
                admin,
                "DEMO_SEED",
                "SEED_ENTERPRISE_DEMO",
                "demo",
                "一键扩充企业演示数据：新增部门 " + result.createdDepartments()
                        + " 个，账号 " + result.createdUsers() + " 个，报销单 " + result.createdClaims() + " 笔",
                null,
                Map.of("departments", result.createdDepartments(), "users", result.createdUsers(), "claims", result.createdClaims())
        );
        return result;
    }

    public List<ApprovalFlowView> approvalFlows() {
        requireAdmin();
        return approvalFlowRuleRepository.findAllByOrderByPriorityAscIdAsc().stream()
                .map(this::toFlowView)
                .toList();
    }

    @Transactional
    public ApprovalFlowView createApprovalFlow(ApprovalFlowInput input) {
        AppUser admin = requireAdmin();
        ApprovalFlowRule saved = approvalFlowRuleRepository.save(ApprovalFlowRule.create(
                input.name().trim(),
                input.departmentId(),
                input.expenseTypeId(),
                input.minAmount(),
                input.requireDirector(),
                input.requireFinanceReview(),
                input.priority(),
                input.enabled()
        ));
        recordAudit(admin, "APPROVAL_FLOW", "CREATE_FLOW", String.valueOf(saved.getId()),
                "新增审批流 " + saved.getName(), null, Map.of("minAmount", saved.getMinAmount()));
        return toFlowView(saved);
    }

    @Transactional
    public ApprovalFlowView updateApprovalFlow(Long id, ApprovalFlowInput input) {
        AppUser admin = requireAdmin();
        ApprovalFlowRule rule = approvalFlowRuleRepository.findById(id)
                .orElseThrow(() -> new BusinessException(404, "审批流模板不存在"));
        rule.update(
                input.name().trim(),
                input.departmentId(),
                input.expenseTypeId(),
                input.minAmount(),
                input.requireDirector(),
                input.requireFinanceReview(),
                input.priority(),
                input.enabled()
        );
        ApprovalFlowRule saved = approvalFlowRuleRepository.save(rule);
        recordAudit(admin, "APPROVAL_FLOW", "UPDATE_FLOW", String.valueOf(id),
                "更新审批流 " + saved.getName(), null, Map.of("minAmount", saved.getMinAmount()));
        return toFlowView(saved);
    }

    @Transactional
    public void deleteApprovalFlow(Long id) {
        AppUser admin = requireAdmin();
        ApprovalFlowRule rule = approvalFlowRuleRepository.findById(id)
                .orElseThrow(() -> new BusinessException(404, "审批流模板不存在"));
        approvalFlowRuleRepository.delete(rule);
        recordAudit(admin, "APPROVAL_FLOW", "DELETE_FLOW", String.valueOf(id), "删除审批流 " + rule.getName(), null, null);
    }

    public List<OutboxEvent> outboxEvents() {
        requireAdmin();
        return outboxRelayService.listRecent();
    }

    public void retryOutboxEvent(Long id) {
        AppUser admin = requireAdmin();
        outboxRelayService.retryEvent(id);
        recordAudit(admin, "OUTBOX", "RETRY_OUTBOX", String.valueOf(id), "手动重投 Outbox 事件 #" + id, null, null);
    }

    public List<DlqManagementService.DlqMessageView> peekDlq() {
        requireAdmin();
        return dlqManagementService.peekDlq(20);
    }

    public int replayDlq() {
        AppUser admin = requireAdmin();
        int count = dlqManagementService.replayAll();
        recordAudit(admin, "MQ_DLQ", "REPLAY_DLQ", RabbitConfig.RECOGNIZE_DLQ,
                "重放死信队列消息 " + count + " 条", null, Map.of("count", count));
        return count;
    }

    public void purgeDlq() {
        AppUser admin = requireAdmin();
        dlqManagementService.purge();
        recordAudit(admin, "MQ_DLQ", "PURGE_DLQ", RabbitConfig.RECOGNIZE_DLQ, "清空死信队列", null, null);
    }

    public List<BudgetView> budgets(String month) {
        requireAdmin();
        String targetMonth = resolveMonth(month);
        departmentBudgetService.ensureAllDepartmentsInitialized(targetMonth);
        Map<Long, DepartmentBudget> byDept = new HashMap<>();
        departmentBudgetRepository.findByBudgetMonthOrderByDepartmentIdAsc(targetMonth)
                .forEach(b -> byDept.put(b.getDepartmentId(), b));
        return departmentRepository.findAll().stream()
                .map(dept -> {
                    DepartmentBudget budget = byDept.get(dept.getId());
                    BigDecimal limit = budget == null ? BigDecimal.ZERO : budget.getMonthlyLimit();
                    BigDecimal frozen = budget == null ? BigDecimal.ZERO : budget.getFrozenAmount();
                    BigDecimal spent = budget == null ? BigDecimal.ZERO : budget.getSpentAmount();
                    BigDecimal available = limit.subtract(frozen).subtract(spent);
                    BigDecimal used = frozen.add(spent);
                    double usageRate = limit.compareTo(BigDecimal.ZERO) > 0
                            ? used.divide(limit, 4, RoundingMode.HALF_UP).multiply(new BigDecimal("100")).doubleValue()
                            : 0.0;
                    return new BudgetView(dept.getId(), dept.getName(), targetMonth, limit, frozen, spent, available, usageRate);
                })
                .toList();
    }

    @Transactional
    public void upsertBudget(Long departmentId, String month, BigDecimal monthlyLimit) {
        AppUser admin = requireAdmin();
        if (departmentId == null || monthlyLimit == null || monthlyLimit.compareTo(BigDecimal.ZERO) < 0) {
            throw new BusinessException(400, "部门和预算金额不能为空");
        }
        String targetMonth = resolveMonth(month);
        departmentRepository.findById(departmentId).orElseThrow(() -> new BusinessException(404, "部门不存在"));
        DepartmentBudget budget = departmentBudgetRepository.findByDepartmentIdAndBudgetMonth(departmentId, targetMonth)
                .orElse(null);
        BigDecimal beforeLimit = budget == null ? null : budget.getMonthlyLimit();
        if (budget == null) {
            budget = DepartmentBudget.create(departmentId, targetMonth, monthlyLimit);
        } else {
            budget.updateLimit(monthlyLimit);
        }
        departmentBudgetRepository.save(budget);
        dashboardService.evictDashboardCache();
        recordAudit(
                admin,
                "BUDGET",
                "UPSERT_BUDGET",
                departmentId + ":" + targetMonth,
                "设置部门 " + departmentId + " 月度预算 (" + targetMonth + ")",
                beforeLimit == null ? null : Map.of("monthlyLimit", beforeLimit),
                Map.of("monthlyLimit", monthlyLimit)
        );
    }

    public AuditLogPage auditLogs(int page, int size) {
        requireAdmin();
        Page<SystemAuditLogDocument> result = systemAuditLogRepository.findAllByOrderByCreatedAtDesc(
                PageRequest.of(Math.max(0, page), Math.min(100, Math.max(1, size)))
        );
        return new AuditLogPage(result.getContent(), result.getTotalElements(), result.getTotalPages(), result.getNumber(), result.getSize());
    }

    public List<QueueStatusView> mqStatus() {
        requireAdmin();
        List<String> queues = List.of(
                RabbitConfig.RECOGNIZE,
                RabbitConfig.RECOGNIZE_DELAY,
                RabbitConfig.RECOGNIZE_TIMEOUT,
                RabbitConfig.FINANCE_DELAY,
                RabbitConfig.FINANCE_REMIND,
                RabbitConfig.RECOGNIZE_DLQ
        );
        List<QueueStatusView> list = new ArrayList<>();
        for (String queue : queues) {
            try {
                Properties props = amqpAdmin.getQueueProperties(queue);
                int messages = props != null && props.get(RabbitAdmin.QUEUE_MESSAGE_COUNT) instanceof Number n ? n.intValue() : 0;
                int consumers = props != null && props.get(RabbitAdmin.QUEUE_CONSUMER_COUNT) instanceof Number n ? n.intValue() : 0;
                list.add(new QueueStatusView(queue, messages, consumers, true));
            } catch (Exception exception) {
                list.add(new QueueStatusView(queue, 0, 0, false));
            }
        }
        return list;
    }

    public StatsView stats() {
        requireAdmin();
        Map<String, Long> byStatus = new LinkedHashMap<>();
        Map<String, BigDecimal> amountByStatus = new LinkedHashMap<>();
        long totalClaims = 0L;
        for (Object[] row : expenseClaimRepository.countAndSumByStatus()) {
            String status = String.valueOf(row[0]);
            long count = ((Number) row[1]).longValue();
            BigDecimal amount = toBigDecimal(row[2]);
            byStatus.put(status, count);
            amountByStatus.put(status, amount);
            totalClaims += count;
        }

        Map<String, Long> byRisk = new LinkedHashMap<>();
        for (Object[] row : expenseClaimRepository.countByRiskLevel()) {
            byRisk.put(String.valueOf(row[0]), ((Number) row[1]).longValue());
        }

        Map<String, Long> byRule = new LinkedHashMap<>();
        for (Object[] row : riskHitRepository.countByRuleCode()) {
            byRule.put(String.valueOf(row[0]), ((Number) row[1]).longValue());
        }

        Map<Long, String> typeNames = new HashMap<>();
        expenseTypeRepository.findAll().forEach(t -> typeNames.put(t.getId(), t.getName()));
        Map<String, BigDecimal> byExpenseType = new LinkedHashMap<>();
        for (Object[] row : expenseClaimRepository.sumApprovedAmountByCategoryScoped(null)) {
            Long typeId = ((Number) row[0]).longValue();
            byExpenseType.put(typeNames.getOrDefault(typeId, "类型#" + typeId), toBigDecimal(row[1]));
        }

        BigDecimal totalApprovedAmount = amountByStatus.getOrDefault("APPROVED", BigDecimal.ZERO)
                .add(amountByStatus.getOrDefault("PAID", BigDecimal.ZERO));

        String currentMonth = YearMonth.now(SHANGHAI).toString();
        List<BudgetView> departmentBudgets = budgets(currentMonth);

        Instant sevenDaysAgo = LocalDate.now(SHANGHAI).minusDays(6).atStartOfDay(SHANGHAI).toInstant();
        List<DailyTrendPoint> dailyTrend = expenseClaimRepository.countDailySince(sevenDaysAgo).stream()
                .map(row -> new DailyTrendPoint(
                        String.valueOf(row[0]),
                        ((Number) row[1]).longValue(),
                        toBigDecimal(row[2])
                ))
                .toList();

        return new StatsView(
                byStatus,
                amountByStatus,
                byRisk,
                byRule,
                byExpenseType,
                departmentBudgets,
                dailyTrend,
                totalClaims,
                totalApprovedAmount
        );
    }

    private void validateSpelAndLevel(String expression, String riskLevel) {
        try {
            RiskLevel level = RiskLevel.valueOf(riskLevel.trim().toUpperCase());
            if (level == RiskLevel.PASS) {
                throw new BusinessException(400, "动态规则等级只能为 MANUAL 或 REJECT");
            }
        } catch (IllegalArgumentException exception) {
            throw new BusinessException(400, "动态规则等级只能为 MANUAL 或 REJECT");
        }
        spelEvaluator.dryRun(expression, new DynamicSpelRuleEvaluator.DynamicRuleFacts(
                new BigDecimal("100.00"), "餐饮", "测试事由", 1, new BigDecimal("100.00"), "测试商户", 0
        ));
    }

    private CustomRuleView toCustomRuleView(CustomRiskRule rule) {
        return new CustomRuleView(
                rule.getId(),
                rule.getRuleCode(),
                rule.getName(),
                rule.getExpression(),
                rule.getRiskLevel(),
                rule.getMessageTemplate(),
                rule.getScoreWeight(),
                rule.isEnabled(),
                rule.getUpdatedAt()
        );
    }

    private ApprovalFlowView toFlowView(ApprovalFlowRule rule) {
        return new ApprovalFlowView(
                rule.getId(),
                rule.getName(),
                rule.getDepartmentId(),
                rule.getExpenseTypeId(),
                rule.getMinAmount(),
                rule.isRequireDirector(),
                rule.isRequireFinanceReview(),
                rule.getPriority(),
                rule.isEnabled(),
                rule.getUpdatedAt()
        );
    }

    private void recordAudit(
            AppUser operator,
            String module,
            String action,
            String targetKey,
            String summary,
            Map<String, Object> beforeSnapshot,
            Map<String, Object> afterSnapshot
    ) {
        SystemAuditLogDocument doc = SystemAuditLogDocument.create(
                operator.getId(),
                operator.getDisplayName(),
                module,
                action,
                targetKey,
                summary,
                beforeSnapshot,
                afterSnapshot,
                MDC.get(TraceIdFilter.MDC_KEY)
        );
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    saveAuditQuietly(doc);
                }
            });
        } else {
            saveAuditQuietly(doc);
        }
    }

    private void saveAuditQuietly(SystemAuditLogDocument doc) {
        try {
            systemAuditLogRepository.save(doc);
        } catch (Exception exception) {
            log.warn("写入 MongoDB 系统审计日志失败 action={} target={}: {}",
                    doc.getAction(), doc.getTargetKey(), exception.getMessage());
        }
    }

    private static Map<String, Object> ruleSnapshot(RuleSetting rule) {
        Map<String, Object> snap = new LinkedHashMap<>();
        snap.put("enabled", rule.isEnabled());
        if (rule.getManualRatio() != null) snap.put("manualRatio", rule.getManualRatio());
        if (rule.getSerialDays() != null) snap.put("serialDays", rule.getSerialDays());
        if (rule.getFrequentDays() != null) snap.put("frequentDays", rule.getFrequentDays());
        if (rule.getFrequentCount() != null) snap.put("frequentCount", rule.getFrequentCount());
        if (rule.getLargeAmount() != null) snap.put("largeAmount", rule.getLargeAmount());
        if (rule.getMaxInvoiceAgeDays() != null) snap.put("maxInvoiceAgeDays", rule.getMaxInvoiceAgeDays());
        return snap;
    }

    private static String resolveMonth(String month) {
        if (month == null || month.isBlank()) {
            return YearMonth.now(SHANGHAI).toString();
        }
        return YearMonth.parse(month.trim()).toString();
    }

    private static BigDecimal toBigDecimal(Object value) {
        if (value == null) {
            return BigDecimal.ZERO;
        }
        if (value instanceof BigDecimal bd) {
            return bd;
        }
        return new BigDecimal(String.valueOf(value));
    }

    private AppUser requireAdmin() {
        AppUser user = currentUser.require();
        if (user.getRole() != Role.ADMIN) {
            throw new BusinessException(403, "只有管理员可以操作");
        }
        return user;
    }

    private RuleView ruleView(RuleSetting rule) {
        return new RuleView(
                rule.getRuleCode(),
                rule.getManualRatio(),
                rule.getSerialDays(),
                rule.getFrequentDays(),
                rule.getFrequentCount(),
                rule.getLargeAmount(),
                rule.getMaxInvoiceAgeDays(),
                rule.isEnabled()
        );
    }

    public record CreateUser(String username, String displayName, Role role, Long departmentId, Long managerId) {
    }

    public record UserView(
            Long id,
            String username,
            String displayName,
            String role,
            Long departmentId,
            String departmentName,
            Long managerId,
            String managerName,
            boolean enabled
    ) {
    }

    public record DepartmentView(Long id, String name) {
    }

    public record CompanyView(
            @NotBlank @Size(max = 128) String companyName,
            @NotBlank @Size(max = 128) String buyerName,
            @NotBlank @Size(max = 32) String buyerTaxNo
    ) {
    }

    public record RuleView(
            String ruleCode,
            BigDecimal manualRatio,
            Integer serialDays,
            Integer frequentDays,
            Integer frequentCount,
            BigDecimal largeAmount,
            Integer maxInvoiceAgeDays,
            boolean enabled
    ) {
    }

    public record CustomRuleInput(
            @NotBlank String ruleCode,
            @NotBlank String name,
            @NotBlank String expression,
            @NotBlank String riskLevel,
            @NotBlank String messageTemplate,
            int scoreWeight,
            boolean enabled
    ) {
    }

    public record CustomRuleView(
            Long id,
            String ruleCode,
            String name,
            String expression,
            String riskLevel,
            String messageTemplate,
            int scoreWeight,
            boolean enabled,
            Instant updatedAt
    ) {
    }

    public record CustomRuleTestInput(
            @NotBlank String expression,
            BigDecimal claimAmount,
            String expenseTypeName,
            String reason,
            int invoiceCount,
            BigDecimal maxInvoiceTotal,
            String sellerNames,
            int riskScore
    ) {
    }

    public record ApprovalFlowInput(
            @NotBlank String name,
            Long departmentId,
            Long expenseTypeId,
            @NotNull @DecimalMin("0.00") BigDecimal minAmount,
            boolean requireDirector,
            boolean requireFinanceReview,
            int priority,
            boolean enabled
    ) {
    }

    public record ApprovalFlowView(
            Long id,
            String name,
            Long departmentId,
            Long expenseTypeId,
            BigDecimal minAmount,
            boolean requireDirector,
            boolean requireFinanceReview,
            int priority,
            boolean enabled,
            Instant updatedAt
    ) {
    }

    public record BudgetView(
            Long departmentId,
            String departmentName,
            String budgetMonth,
            BigDecimal monthlyLimit,
            BigDecimal frozenAmount,
            BigDecimal spentAmount,
            BigDecimal availableAmount,
            double usagePercent
    ) {
    }

    public record DailyTrendPoint(String day, long count, BigDecimal amount) {
    }

    public record StatsView(
            Map<String, Long> byStatus,
            Map<String, BigDecimal> amountByStatus,
            Map<String, Long> byRisk,
            Map<String, Long> byRule,
            Map<String, BigDecimal> byExpenseType,
            List<BudgetView> departmentBudgets,
            List<DailyTrendPoint> dailyTrend,
            long totalClaims,
            BigDecimal totalApprovedAmount
    ) {
    }

    public record ExpenseView(Long id, String name, BigDecimal limitAmount, boolean enabled) {
    }

    public record QueueStatusView(String name, int messages, int consumers, boolean available) {
    }

    public record AuditLogPage(
            List<SystemAuditLogDocument> items,
            long total,
            int totalPages,
            int page,
            int size
    ) {
    }
}

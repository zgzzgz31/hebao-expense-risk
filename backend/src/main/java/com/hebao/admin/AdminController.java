package com.hebao.admin;

import com.hebao.claim.ClaimService;
import com.hebao.common.ApiResponse;
import com.hebao.notify.NotificationService;
import com.hebao.outbox.OutboxEvent;
import com.hebao.risk.AiAssistantService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class AdminController {

    private final AdminService adminService;
    private final NotificationService notificationService;

    public AdminController(AdminService adminService, NotificationService notificationService) {
        this.adminService = adminService;
        this.notificationService = notificationService;
    }

    @GetMapping("/users")
    public ApiResponse<List<AdminService.UserView>> users() {
        return ApiResponse.ok(adminService.users());
    }

    @GetMapping("/departments")
    public ApiResponse<List<AdminService.DepartmentView>> departments() {
        return ApiResponse.ok(adminService.departments());
    }

    @PostMapping("/users")
    public ApiResponse<AdminService.UserView> createUser(@Valid @RequestBody AdminService.CreateUser request) {
        return ApiResponse.ok(adminService.createUser(request));
    }

    @PutMapping("/users/{id}/status")
    public ApiResponse<Void> updateUserStatus(@PathVariable Long id, @RequestBody UserStatusBody body) {
        adminService.updateUserStatus(id, body.enabled());
        return ApiResponse.ok(null);
    }

    @PostMapping("/users/{id}/reset-password")
    public ApiResponse<Void> resetPassword(@PathVariable Long id) {
        adminService.resetPassword(id);
        return ApiResponse.ok(null);
    }

    @GetMapping("/admin/expense-types")
    public ApiResponse<List<AdminService.ExpenseView>> expenseTypes() {
        return ApiResponse.ok(adminService.expenseTypes());
    }

    @PostMapping("/expense-types")
    public ApiResponse<AdminService.ExpenseView> createExpenseType(@Valid @RequestBody ExpenseBody body) {
        return ApiResponse.ok(adminService.createExpenseType(body.name(), body.limitAmount(), body.enabled()));
    }

    @PutMapping("/expense-types/{id}")
    public ApiResponse<Void> updateExpenseType(@PathVariable Long id, @Valid @RequestBody ExpenseBody body) {
        adminService.updateExpenseType(id, body.name(), body.limitAmount(), body.enabled());
        return ApiResponse.ok(null);
    }

    @GetMapping("/settings/company")
    public ApiResponse<AdminService.CompanyView> company() {
        return ApiResponse.ok(adminService.company());
    }

    @PutMapping("/settings/company")
    public ApiResponse<Void> updateCompany(@Valid @RequestBody AdminService.CompanyView body) {
        adminService.updateCompany(body.companyName(), body.buyerName(), body.buyerTaxNo());
        return ApiResponse.ok(null);
    }

    @GetMapping("/settings/rules")
    public ApiResponse<List<AdminService.RuleView>> rules() {
        return ApiResponse.ok(adminService.rules());
    }

    @PutMapping("/settings/rules/{code}")
    public ApiResponse<Void> updateRule(@PathVariable String code, @RequestBody RuleBody body) {
        adminService.updateRule(
                code,
                body.manualRatio(),
                body.serialDays(),
                body.frequentDays(),
                body.frequentCount(),
                body.largeAmount(),
                body.maxInvoiceAgeDays(),
                body.enabled()
        );
        return ApiResponse.ok(null);
    }

    @GetMapping("/admin/custom-rules")
    public ApiResponse<List<AdminService.CustomRuleView>> customRules() {
        return ApiResponse.ok(adminService.customRules());
    }

    @PostMapping("/admin/custom-rules")
    public ApiResponse<AdminService.CustomRuleView> createCustomRule(@Valid @RequestBody AdminService.CustomRuleInput input) {
        return ApiResponse.ok(adminService.createCustomRule(input));
    }

    @PutMapping("/admin/custom-rules/{id}")
    public ApiResponse<AdminService.CustomRuleView> updateCustomRule(
            @PathVariable Long id,
            @Valid @RequestBody AdminService.CustomRuleInput input
    ) {
        return ApiResponse.ok(adminService.updateCustomRule(id, input));
    }

    @DeleteMapping("/admin/custom-rules/{id}")
    public ApiResponse<Void> deleteCustomRule(@PathVariable Long id) {
        adminService.deleteCustomRule(id);
        return ApiResponse.ok(null);
    }

    @PostMapping("/admin/custom-rules/test")
    public ApiResponse<Map<String, Boolean>> testCustomRule(@Valid @RequestBody AdminService.CustomRuleTestInput input) {
        return ApiResponse.ok(Map.of("matched", adminService.testCustomRule(input)));
    }

    @PostMapping("/admin/custom-rules/ai-generate")
    public ApiResponse<AiAssistantService.GeneratedSpelRule> aiGenerateCustomRule(@Valid @RequestBody AiPromptBody body) {
        return ApiResponse.ok(adminService.aiGenerateCustomRule(body.prompt()));
    }

    @PostMapping("/admin/ai-report")
    public ApiResponse<AiAssistantService.MonthlyReportView> aiMonthlyReport() {
        return ApiResponse.ok(adminService.aiMonthlyReport());
    }

    @PostMapping("/admin/seed-demo")
    public ApiResponse<DemoDataSeederService.SeedResult> seedDemoData() {
        return ApiResponse.ok(adminService.seedDemoData());
    }

    @GetMapping("/admin/approval-flows")
    public ApiResponse<List<AdminService.ApprovalFlowView>> approvalFlows() {
        return ApiResponse.ok(adminService.approvalFlows());
    }

    @PostMapping("/admin/approval-flows")
    public ApiResponse<AdminService.ApprovalFlowView> createApprovalFlow(@Valid @RequestBody AdminService.ApprovalFlowInput input) {
        return ApiResponse.ok(adminService.createApprovalFlow(input));
    }

    @PutMapping("/admin/approval-flows/{id}")
    public ApiResponse<AdminService.ApprovalFlowView> updateApprovalFlow(
            @PathVariable Long id,
            @Valid @RequestBody AdminService.ApprovalFlowInput input
    ) {
        return ApiResponse.ok(adminService.updateApprovalFlow(id, input));
    }

    @DeleteMapping("/admin/approval-flows/{id}")
    public ApiResponse<Void> deleteApprovalFlow(@PathVariable Long id) {
        adminService.deleteApprovalFlow(id);
        return ApiResponse.ok(null);
    }

    @GetMapping("/admin/outbox")
    public ApiResponse<List<OutboxEvent>> outboxEvents() {
        return ApiResponse.ok(adminService.outboxEvents());
    }

    @PostMapping("/admin/outbox/{id}/retry")
    public ApiResponse<Void> retryOutboxEvent(@PathVariable Long id) {
        adminService.retryOutboxEvent(id);
        return ApiResponse.ok(null);
    }

    @GetMapping("/admin/mq/dlq")
    public ApiResponse<List<DlqManagementService.DlqMessageView>> peekDlq() {
        return ApiResponse.ok(adminService.peekDlq());
    }

    @PostMapping("/admin/mq/dlq/replay-all")
    public ApiResponse<Map<String, Integer>> replayDlq() {
        return ApiResponse.ok(Map.of("replayed", adminService.replayDlq()));
    }

    @PostMapping("/admin/mq/dlq/purge")
    public ApiResponse<Void> purgeDlq() {
        adminService.purgeDlq();
        return ApiResponse.ok(null);
    }

    @GetMapping("/admin/budgets")
    public ApiResponse<List<AdminService.BudgetView>> budgets(@RequestParam(required = false) String month) {
        return ApiResponse.ok(adminService.budgets(month));
    }

    @PutMapping("/admin/budgets")
    public ApiResponse<Void> upsertBudget(@Valid @RequestBody BudgetBody body) {
        adminService.upsertBudget(body.departmentId(), body.budgetMonth(), body.monthlyLimit());
        return ApiResponse.ok(null);
    }

    @GetMapping("/admin/audit-logs")
    public ApiResponse<AdminService.AuditLogPage> auditLogs(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return ApiResponse.ok(adminService.auditLogs(page, size));
    }

    @GetMapping("/admin/mq-status")
    public ApiResponse<List<AdminService.QueueStatusView>> mqStatus() {
        return ApiResponse.ok(adminService.mqStatus());
    }

    @GetMapping("/stats/overview")
    public ApiResponse<AdminService.StatsView> stats() {
        return ApiResponse.ok(adminService.stats());
    }

    @GetMapping(value = "/notifications", params = "!page")
    public ApiResponse<List<NotificationService.NoticeView>> notifications() {
        return ApiResponse.ok(notificationService.list());
    }

    @GetMapping(value = "/notifications", params = "page")
    public ApiResponse<ClaimService.PageResult<NotificationService.NoticeView>> notificationsPage(
            @RequestParam(defaultValue = "false") boolean unreadOnly,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return ApiResponse.ok(notificationService.page(unreadOnly, page, size));
    }

    @GetMapping("/notifications/page")
    public ApiResponse<ClaimService.PageResult<NotificationService.NoticeView>> notificationsPageAlias(
            @RequestParam(defaultValue = "false") boolean unreadOnly,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return ApiResponse.ok(notificationService.page(unreadOnly, page, size));
    }

    @GetMapping("/notifications/unread-count")
    public ApiResponse<Long> unreadCount() {
        return ApiResponse.ok(notificationService.unreadCount());
    }

    @PostMapping("/notifications/{id}/read")
    public ApiResponse<Void> read(@PathVariable Long id) {
        notificationService.markRead(id);
        return ApiResponse.ok(null);
    }

    @PostMapping("/notifications/read-all")
    public ApiResponse<Void> readAll() {
        notificationService.markAllRead();
        return ApiResponse.ok(null);
    }

    public record ExpenseBody(
            @NotBlank String name,
            @NotNull @DecimalMin("0.01") BigDecimal limitAmount,
            boolean enabled
    ) {
    }

    public record RuleBody(
            BigDecimal manualRatio,
            Integer serialDays,
            Integer frequentDays,
            Integer frequentCount,
            BigDecimal largeAmount,
            Integer maxInvoiceAgeDays,
            Boolean enabled
    ) {
    }

    public record UserStatusBody(boolean enabled) {
    }

    public record BudgetBody(
            @NotNull Long departmentId,
            String budgetMonth,
            @NotNull @DecimalMin("0.00") BigDecimal monthlyLimit
    ) {
    }

    public record AiPromptBody(@NotBlank String prompt) {
    }
}

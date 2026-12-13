package com.hebao.claim;

import com.hebao.admin.ApprovalFlowService;
import com.hebao.admin.DepartmentBudgetService;
import com.hebao.common.BusinessException;
import com.hebao.common.ConfigCacheService;
import com.hebao.common.DataMaskingUtil;
import com.hebao.common.HebaoMetrics;
import com.hebao.config.PostCommitExecutor;
import com.hebao.file.ArchiveVoucherService;
import com.hebao.notify.NotificationService;
import com.hebao.recognition.RecognitionService;
import com.hebao.risk.RiskAuditSnapshotRepository;
import com.hebao.risk.RiskContextService;
import com.hebao.risk.RiskEngine;
import com.hebao.risk.RiskLevel;
import com.hebao.user.AppUser;
import com.hebao.user.AppUserRepository;
import com.hebao.user.CurrentUser;
import com.hebao.user.Role;
import com.hebao.wallet.InvoiceWalletService;
import jakarta.persistence.EntityManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Service
public class ReviewService {

    private static final Logger log = LoggerFactory.getLogger(ReviewService.class);
    private static final List<String> FINANCE_HISTORY_STATUSES = List.of(
            ExpenseClaim.PAID, ExpenseClaim.PENDING_MANAGER, ExpenseClaim.REJECTED
    );

    private final CurrentUser currentUser;
    private final ExpenseClaimRepository expenseClaimRepository;
    private final ClaimItemRepository claimItemRepository;
    private final InvoiceRecordRepository invoiceRecordRepository;
    private final PaymentBatchRepository paymentBatchRepository;
    private final RiskHitRepository riskHitRepository;
    private final OperationLogRepository operationLogRepository;
    private final AppUserRepository appUserRepository;
    private final EntityManager entityManager;
    private final NotificationService notificationService;
    private final RiskContextService riskContextService;
    private final RiskAuditSnapshotRepository riskAuditSnapshotRepository;
    private final ConfigCacheService configCacheService;
    private final ClaimService claimService;
    private final DepartmentBudgetService departmentBudgetService;
    private final ApprovalFlowService approvalFlowService;
    private final ArchiveVoucherService archiveVoucherService;
    private final InvoiceWalletService invoiceWalletService;
    private final HebaoMetrics hebaoMetrics;
    private final PostCommitExecutor postCommitExecutor;
    private final TransactionTemplate txTemplate;

    public ReviewService(
            CurrentUser currentUser,
            ExpenseClaimRepository expenseClaimRepository,
            ClaimItemRepository claimItemRepository,
            InvoiceRecordRepository invoiceRecordRepository,
            PaymentBatchRepository paymentBatchRepository,
            RiskHitRepository riskHitRepository,
            OperationLogRepository operationLogRepository,
            AppUserRepository appUserRepository,
            EntityManager entityManager,
            NotificationService notificationService,
            RiskContextService riskContextService,
            RiskAuditSnapshotRepository riskAuditSnapshotRepository,
            ConfigCacheService configCacheService,
            ClaimService claimService,
            DepartmentBudgetService departmentBudgetService,
            ApprovalFlowService approvalFlowService,
            ArchiveVoucherService archiveVoucherService,
            InvoiceWalletService invoiceWalletService,
            HebaoMetrics hebaoMetrics,
            PostCommitExecutor postCommitExecutor,
            PlatformTransactionManager transactionManager
    ) {
        this.currentUser = currentUser;
        this.expenseClaimRepository = expenseClaimRepository;
        this.claimItemRepository = claimItemRepository;
        this.invoiceRecordRepository = invoiceRecordRepository;
        this.paymentBatchRepository = paymentBatchRepository;
        this.riskHitRepository = riskHitRepository;
        this.operationLogRepository = operationLogRepository;
        this.appUserRepository = appUserRepository;
        this.entityManager = entityManager;
        this.notificationService = notificationService;
        this.riskContextService = riskContextService;
        this.riskAuditSnapshotRepository = riskAuditSnapshotRepository;
        this.configCacheService = configCacheService;
        this.claimService = claimService;
        this.departmentBudgetService = departmentBudgetService;
        this.approvalFlowService = approvalFlowService;
        this.archiveVoucherService = archiveVoucherService;
        this.invoiceWalletService = invoiceWalletService;
        this.hebaoMetrics = hebaoMetrics;
        this.postCommitExecutor = postCommitExecutor;
        this.txTemplate = new TransactionTemplate(transactionManager);
    }

    public List<ClaimService.ClaimSummary> financeQueue() {
        requireRole(Role.FINANCE);
        return claimService.toSummaries(
                expenseClaimRepository.findByStatusOrderBySubmittedAtAsc(ExpenseClaim.PENDING_FINANCE)
        );
    }

    public List<ClaimService.ClaimSummary> financePayouts() {
        requireRole(Role.FINANCE);
        return claimService.toSummaries(
                expenseClaimRepository.findByStatusOrderBySubmittedAtAsc(ExpenseClaim.APPROVED)
        );
    }

    public List<ClaimService.ClaimSummary> financeHistory() {
        requireRole(Role.FINANCE);
        return claimService.toSummaries(
                expenseClaimRepository.findByStatusInOrderBySubmittedAtDesc(FINANCE_HISTORY_STATUSES)
        );
    }

    public ClaimService.PageResult<ClaimService.ClaimSummary> financeHistoryPage(int page, int size) {
        requireRole(Role.FINANCE);
        int safePage = Math.max(0, page);
        int safeSize = Math.min(100, Math.max(1, size));
        Page<ExpenseClaim> result = expenseClaimRepository.findByStatusIn(
                FINANCE_HISTORY_STATUSES,
                PageRequest.of(safePage, safeSize, Sort.by(Sort.Direction.DESC, "submittedAt"))
        );
        return new ClaimService.PageResult<>(
                claimService.toSummaries(result.getContent()),
                result.getTotalElements(),
                result.getTotalPages(),
                result.getNumber(),
                result.getSize()
        );
    }

    public List<ClaimService.ClaimSummary> approvalQueue() {
        AppUser user = requireRole(Role.MANAGER);
        List<ExpenseClaim> assigned = expenseClaimRepository
                .findByStatusAndCurrentApproverIdOrderBySubmittedAtAsc(ExpenseClaim.PENDING_MANAGER, user.getId());
        return claimService.toSummaries(assigned);
    }

    /**
     * 先在行锁事务外完成 R011 AI 语义合规审查，再进入短事务加锁核验落库，杜绝外部 HTTP 耗尽数据库连接池。
     */
    public void confirm(Long claimId, List<InvoiceConfirm> edits) {
        AppUser finance = requireRole(Role.FINANCE);
        ExpenseClaim snapshotClaim = expenseClaimRepository.findById(claimId)
                .orElseThrow(() -> new BusinessException(404, "报销单不存在"));
        if (!ExpenseClaim.PENDING_FINANCE.equals(snapshotClaim.getStatus())) {
            throw new BusinessException(409, "单据状态已变化");
        }
        Map<Long, InvoiceConfirm> byId = new HashMap<>();
        for (InvoiceConfirm edit : edits) {
            byId.put(edit.invoiceId(), edit);
        }
        List<InvoiceRecord> preInvoices = invoiceRecordRepository.findByClaimId(claimId);
        List<String> editedSellers = new ArrayList<>();
        for (InvoiceRecord inv : preInvoices) {
            InvoiceConfirm edit = byId.get(inv.getId());
            if (edit == null) {
                throw new BusinessException(400, "请确认每一张发票");
            }
            boolean allowClear = Boolean.TRUE.equals(edit.fullEdit());
            String seller = allowClear
                    ? (edit.sellerName() == null || edit.sellerName().isBlank() ? null : edit.sellerName().trim())
                    : (edit.sellerName() != null
                    ? (edit.sellerName().isBlank() ? null : edit.sellerName().trim())
                    : inv.getRecognizedSellerName());
            if (seller != null && !seller.isBlank()) {
                editedSellers.add(seller);
            }
        }
        RiskContextService.PrecomputedSemantic precomputedSemantic =
                riskContextService.precomputeSemanticOutsideTx(snapshotClaim, editedSellers.stream().distinct().toList());

        try {
            txTemplate.executeWithoutResult(status -> {
                ExpenseClaim claim = lock(claimId, ExpenseClaim.PENDING_FINANCE);
                List<InvoiceRecord> invoices = invoiceRecordRepository.lockByClaimId(claimId);
                for (InvoiceRecord invoice : invoices) {
                    InvoiceConfirm edit = byId.get(invoice.getId());
                    if (edit == null) {
                        throw new BusinessException(400, "请确认每一张发票");
                    }
                    invoice.confirmFields(
                            edit.invoiceCode(),
                            edit.invoiceNumber(),
                            edit.invoiceDate(),
                            edit.sellerName(),
                            edit.sellerTaxNo(),
                            edit.buyerName(),
                            edit.buyerTaxNo(),
                            edit.amount(),
                            edit.tax(),
                            edit.total(),
                            finance.getId(),
                            Boolean.TRUE.equals(edit.fullEdit())
                    );
                }
                RiskContextService.EvaluationResult evaluation = riskContextService.evaluateClaim(
                        claim, invoices, true, "FINANCE_CONFIRM", precomputedSemantic
                );
                RiskEngine.Outcome outcome = evaluation.outcome();
                String rejectMessage = outcome.hits().stream()
                        .filter(hit -> hit.level() == RiskLevel.REJECT)
                        .map(RiskEngine.Hit::message)
                        .findFirst()
                        .orElse(null);
                if (rejectMessage != null) {
                    throw new BusinessException(400, rejectMessage);
                }
                entityManager.flush();
                if (evaluation.semanticSummary() != null) {
                    claim.updateSemanticSummary(evaluation.semanticSummary());
                }
                riskHitRepository.deleteByClaimId(claimId);
                if (!outcome.hits().isEmpty()) {
                    riskHitRepository.saveAll(outcome.hits().stream()
                            .map(hit -> RiskHitRecord.create(claimId, hit.invoiceId(), hit.code(), hit.level(), hit.message()))
                            .toList());
                }
                claim.updateRiskSummary(outcome.riskScore(), RiskContextService.highestRiskLevel(outcome.hits()));
                claim.moveTo(ExpenseClaim.PENDING_MANAGER, null);
                AppUser owner = appUserRepository.findById(claim.getUserId()).orElse(null);
                if (owner != null) {
                    claim.assignApprover(owner.getManagerId(), 1);
                    notificationService.notifyUser(owner.getManagerId(), claimId, "报销单 " + claim.getClaimNo() + " 待你审批");
                }
                operationLogRepository.save(OperationLog.of(claimId, finance.getId(), "FINANCE_CONFIRM", null));
                hebaoMetrics.recordStatusTransition(claim.getStatus());
                notificationService.pushClaimUpdated(claim.getUserId(), claimId, claim.getClaimNo(), claim.getStatus(), null);
                if (owner != null && owner.getManagerId() != null) {
                    notificationService.pushClaimUpdated(owner.getManagerId(), claimId, claim.getClaimNo(), claim.getStatus(), "待你审批");
                }
                notificationService.pushClaimUpdatedToFinance(claimId, claim.getClaimNo(), claim.getStatus(), null);
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        try {
                            riskAuditSnapshotRepository.save(evaluation.snapshot());
                        } catch (Exception exception) {
                            log.warn("写入 MongoDB 财务核验风控快照失败 claimId={}: {}", claimId, exception.getMessage());
                        }
                    }
                });
            });
        } catch (DataIntegrityViolationException exception) {
            if (RecognitionService.isDuplicateInvoiceConstraint(exception)) {
                throw new BusinessException(400, "重复报销：该发票号码或原件已被其他报销单占用");
            }
            throw new BusinessException(400, "票面字段格式或长度不符合入库约束");
        }
    }

    @Transactional
    public void rejectByFinance(Long claimId, String reason) {
        AppUser finance = requireRole(Role.FINANCE);
        String text = requireReason(reason);
        ExpenseClaim claim = lock(claimId, ExpenseClaim.PENDING_FINANCE);
        invoiceRecordRepository.lockByClaimId(claimId).forEach(InvoiceRecord::clearOccupy);
        invoiceWalletService.releaseForClaim(claimId);
        departmentBudgetService.releaseForClaim(claim);
        claim.moveTo(ExpenseClaim.REJECTED, text);
        operationLogRepository.save(OperationLog.of(claimId, finance.getId(), "FINANCE_REJECT", text));
        notificationService.notifyUser(claim.getUserId(), claimId, "报销单 " + claim.getClaimNo() + " 已被财务驳回");
        hebaoMetrics.recordStatusTransition(claim.getStatus());
        notificationService.pushClaimUpdated(claim.getUserId(), claimId, claim.getClaimNo(), claim.getStatus(), text);
        notificationService.pushClaimUpdatedToFinance(claimId, claim.getClaimNo(), claim.getStatus(), text);
    }

    @Transactional
    public void approve(Long claimId) {
        AppUser manager = requireRole(Role.MANAGER);
        ExpenseClaim claim = lock(claimId, ExpenseClaim.PENDING_MANAGER);
        if (!canApproveClaim(manager, claim)) {
            throw new BusinessException(403, "你不是该单据的当前审批人");
        }
        AppUser owner = appUserRepository.findById(claim.getUserId()).orElse(null);
        Long deptId = owner == null ? null : owner.getDepartmentId();
        List<ClaimItem> claimItems = claimItemRepository.findByClaimIdOrderByIdAsc(claimId);
        ApprovalFlowService.MatchedFlow flow = approvalFlowService.matchForClaim(
                deptId, claim.getExpenseTypeId(), claim.getClaimAmount(), claimItems
        );
        boolean overBudget = departmentBudgetService.isOverBudget(claim.getUserId(), claim.getBudgetMonth());
        BigDecimal largeThreshold = largeAmountThreshold();
        boolean needsDirectorEscalation = claim.getApprovalStage() <= 1
                && manager.getManagerId() != null
                && (flow.requireDirector() || overBudget || claim.getClaimAmount().compareTo(largeThreshold) >= 0);

        if (needsDirectorEscalation) {
            String escalateReason = overBudget
                    ? "直属主管初审通过，部门预算超支升级至总监复核"
                    : "直属主管初审通过，命中「" + flow.flowName() + "」升级至总监复核";
            claim.moveTo(ExpenseClaim.PENDING_MANAGER, null);
            claim.assignApprover(manager.getManagerId(), 2);
            operationLogRepository.save(OperationLog.of(
                    claimId,
                    manager.getId(),
                    "MANAGER_APPROVE_ESCALATE",
                    escalateReason
            ));
            notificationService.notifyUser(
                    manager.getManagerId(),
                    claimId,
                    "报销单 " + claim.getClaimNo() + " 待你复核审批"
            );
            notificationService.pushClaimUpdated(claim.getUserId(), claimId, claim.getClaimNo(), claim.getStatus(), escalateReason);
            notificationService.pushClaimUpdatedToUsers(
                    List.of(manager.getId(), manager.getManagerId()),
                    claimId,
                    claim.getClaimNo(),
                    claim.getStatus(),
                    escalateReason
            );
            return;
        }

        claim.assignApprover(null, 3);
        claim.moveTo(ExpenseClaim.APPROVED, null);
        departmentBudgetService.consumeForClaim(claim);
        operationLogRepository.save(OperationLog.of(claimId, manager.getId(), "MANAGER_APPROVE", null));
        notificationService.notifyUser(claim.getUserId(), claimId, "报销单 " + claim.getClaimNo() + " 已审批通过，等待财务打款");
        notificationService.notifyFinance(claimId, "报销单 " + claim.getClaimNo() + " 已审批通过，请安排打款");
        hebaoMetrics.recordStatusTransition(claim.getStatus());
        notificationService.pushClaimUpdatedToUsers(
                List.of(claim.getUserId(), manager.getId()),
                claimId,
                claim.getClaimNo(),
                claim.getStatus(),
                null
        );
        notificationService.pushClaimUpdatedToFinance(claimId, claim.getClaimNo(), claim.getStatus(), "待打款归档");
    }

    /**
     * 按 (departmentId, claimId) 全局升序获取行锁，彻底消除跨部门预算表与单据表的循环等待死锁。
     */
    @Transactional
    public BatchApproveResult batchApprove(List<Long> claimIds) {
        requireRole(Role.MANAGER);
        if (claimIds == null || claimIds.isEmpty()) {
            throw new BusinessException(400, "请至少勾选 1 笔待审批报销单");
        }
        List<Long> orderedIds = sortClaimIdsByDepartmentAndId(new LinkedHashSet<>(claimIds));
        int approved = 0;
        int escalated = 0;
        for (Long id : orderedIds) {
            approve(id);
            ExpenseClaim updated = expenseClaimRepository.findById(id).orElseThrow();
            if (ExpenseClaim.APPROVED.equals(updated.getStatus())) {
                approved++;
            } else {
                escalated++;
            }
        }
        return new BatchApproveResult(approved, escalated);
    }

    private List<Long> sortClaimIdsByDepartmentAndId(LinkedHashSet<Long> uniqueIds) {
        List<ExpenseClaim> preloaded = expenseClaimRepository.findAllById(uniqueIds);
        Map<Long, Long> claimUserMap = new HashMap<>();
        preloaded.forEach(c -> claimUserMap.put(c.getId(), c.getUserId()));
        Map<Long, Long> userDeptMap = new HashMap<>();
        appUserRepository.findAllById(claimUserMap.values().stream().filter(Objects::nonNull).distinct().toList())
                .forEach(u -> userDeptMap.put(u.getId(), u.getDepartmentId()));

        List<Long> sorted = new ArrayList<>(uniqueIds);
        sorted.sort(Comparator
                .comparing((Long cid) -> {
                    Long uid = claimUserMap.get(cid);
                    return uid == null ? 0L : userDeptMap.getOrDefault(uid, 0L);
                })
                .thenComparing(Comparator.naturalOrder()));
        return sorted;
    }

    @Transactional
    public void rejectByManager(Long claimId, String reason) {
        AppUser manager = requireRole(Role.MANAGER);
        String text = requireReason(reason);
        ExpenseClaim claim = lock(claimId, ExpenseClaim.PENDING_MANAGER);
        if (!canApproveClaim(manager, claim)) {
            throw new BusinessException(403, "你不是该单据的当前审批人");
        }
        invoiceRecordRepository.lockByClaimId(claimId).forEach(InvoiceRecord::clearOccupy);
        invoiceWalletService.releaseForClaim(claimId);
        departmentBudgetService.releaseForClaim(claim);
        claim.moveTo(ExpenseClaim.REJECTED, text);
        operationLogRepository.save(OperationLog.of(claimId, manager.getId(), "MANAGER_REJECT", text));
        notificationService.notifyUser(claim.getUserId(), claimId, "报销单 " + claim.getClaimNo() + " 已被审批人驳回");
        hebaoMetrics.recordStatusTransition(claim.getStatus());
        notificationService.pushClaimUpdatedToUsers(
                List.of(claim.getUserId(), manager.getId()),
                claimId,
                claim.getClaimNo(),
                claim.getStatus(),
                text
        );
    }

    @Transactional
    public void pay(Long claimId, String paymentRef) {
        AppUser finance = requireRole(Role.FINANCE);
        String ref = paymentRef == null ? "" : paymentRef.trim();
        if (ref.length() < 3 || ref.length() > 64) {
            throw new BusinessException(400, "请输入 3~64 位的银行打款凭证号");
        }
        ExpenseClaim claim = lock(claimId, ExpenseClaim.APPROVED);
        if (claim.getPaymentBatchId() != null) {
            PaymentBatch existingBatch = paymentBatchRepository.findById(claim.getPaymentBatchId()).orElse(null);
            if (existingBatch != null
                    && (PaymentBatch.PENDING.equals(existingBatch.getStatus()) || PaymentBatch.FAILED.equals(existingBatch.getStatus()))) {
                throw new BusinessException(409, "该单据已关联在途/待重试付款批次 " + existingBatch.getBatchNo() + "，请通过付款批次重试");
            }
        }
        claim.markPaid(finance.getId(), ref);
        operationLogRepository.save(OperationLog.of(claimId, finance.getId(), "FINANCE_PAY", "打款凭证：" + ref));
        expenseClaimRepository.save(claim);
        notificationService.notifyUser(claim.getUserId(), claimId, "报销单 " + claim.getClaimNo() + " 已完成打款");
        hebaoMetrics.recordStatusTransition(claim.getStatus());
        notificationService.pushClaimUpdated(claim.getUserId(), claimId, claim.getClaimNo(), claim.getStatus(), DataMaskingUtil.maskBankRef(ref));
        notificationService.pushClaimUpdatedToFinance(claimId, claim.getClaimNo(), claim.getStatus(), DataMaskingUtil.maskBankRef(ref));

        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                postCommitExecutor.submit("voucher-archive-" + claimId,
                        () -> archiveVoucherService.archiveAfterCommitQuietly(claimId));
            }
        });
    }

    @Transactional
    public void cancel(Long claimId) {
        AppUser user = currentUser.require();
        ExpenseClaim claim = expenseClaimRepository.lockById(claimId)
                .orElseThrow(() -> new BusinessException(404, "报销单不存在"));
        if (!claim.getUserId().equals(user.getId())) {
            throw new BusinessException(403, "只能撤回自己的报销单");
        }
        String previousStatus = claim.getStatus();
        Long previousApproverId = claim.getCurrentApproverId();
        boolean cancellable = ExpenseClaim.RECOGNIZING.equals(previousStatus)
                || ExpenseClaim.PENDING_FINANCE.equals(previousStatus)
                || (ExpenseClaim.PENDING_MANAGER.equals(previousStatus) && claim.getApprovalStage() <= 1);
        if (!cancellable) {
            throw new BusinessException(400, "当前状态不能撤回");
        }
        invoiceRecordRepository.lockByClaimId(claimId).forEach(InvoiceRecord::clearOccupy);
        invoiceWalletService.releaseForClaim(claimId);
        departmentBudgetService.releaseForClaim(claim);
        claim.moveTo(ExpenseClaim.CANCELLED, null);
        operationLogRepository.save(OperationLog.of(claimId, user.getId(), "CANCEL", null));
        hebaoMetrics.recordStatusTransition(claim.getStatus());
        notificationService.pushClaimUpdated(claim.getUserId(), claimId, claim.getClaimNo(), claim.getStatus(), null);
        if (ExpenseClaim.PENDING_FINANCE.equals(previousStatus)) {
            notificationService.pushClaimUpdatedToFinance(claimId, claim.getClaimNo(), claim.getStatus(), "申请人已撤回");
        } else if (ExpenseClaim.PENDING_MANAGER.equals(previousStatus) && previousApproverId != null) {
            notificationService.pushClaimUpdated(previousApproverId, claimId, claim.getClaimNo(), claim.getStatus(), "申请人已撤回");
        }
    }

    private BigDecimal largeAmountThreshold() {
        RuleSetting r008 = configCacheService.getRuleSettingsMap().get("R008");
        if (r008 != null && r008.getLargeAmount() != null) {
            return r008.getLargeAmount();
        }
        return new BigDecimal("5000.00");
    }

    private ExpenseClaim lock(Long claimId, String expectedStatus) {
        ExpenseClaim claim = expenseClaimRepository.lockById(claimId)
                .orElseThrow(() -> new BusinessException(404, "报销单不存在"));
        if (!expectedStatus.equals(claim.getStatus())) {
            throw new BusinessException(409, "单据状态已变化");
        }
        return claim;
    }

    private AppUser requireRole(Role role) {
        AppUser user = currentUser.require();
        if (user.getRole() != role) {
            throw new BusinessException(403, "无权执行该操作");
        }
        return user;
    }

    private boolean canApproveClaim(AppUser manager, ExpenseClaim claim) {
        if (claim.getCurrentApproverId() != null) {
            return manager.getId().equals(claim.getCurrentApproverId());
        }
        return appUserRepository.findById(claim.getUserId())
                .map(owner -> manager.getId().equals(owner.getManagerId()))
                .orElse(false);
    }

    private static String requireReason(String reason) {
        if (reason == null || reason.trim().length() < 5) {
            throw new BusinessException(400, "驳回理由至少 5 个字");
        }
        return reason.trim();
    }

    public record InvoiceConfirm(
            Long invoiceId,
            String invoiceCode,
            String invoiceNumber,
            LocalDate invoiceDate,
            String sellerName,
            String sellerTaxNo,
            String buyerName,
            String buyerTaxNo,
            BigDecimal amount,
            BigDecimal tax,
            BigDecimal total,
            Boolean fullEdit
    ) {
        public InvoiceConfirm(
                Long invoiceId,
                String invoiceCode,
                String invoiceNumber,
                LocalDate invoiceDate,
                String sellerName,
                String sellerTaxNo,
                String buyerName,
                String buyerTaxNo,
                BigDecimal amount,
                BigDecimal tax,
                BigDecimal total
        ) {
            this(invoiceId, invoiceCode, invoiceNumber, invoiceDate, sellerName, sellerTaxNo,
                    buyerName, buyerTaxNo, amount, tax, total, false);
        }

        public InvoiceConfirm(Long invoiceId, String buyerName, String invoiceNumber, BigDecimal total) {
            this(invoiceId, null, invoiceNumber, null, null, null, buyerName, null, null, null, total, false);
        }
    }

    public record BatchApproveResult(int approvedCount, int escalatedCount) {
    }
}

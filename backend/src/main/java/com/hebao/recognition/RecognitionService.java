package com.hebao.recognition;

import com.hebao.admin.ApprovalFlowService;
import com.hebao.admin.DepartmentBudgetService;
import com.hebao.claim.ClaimEventPublisher;
import com.hebao.claim.ClaimItem;
import com.hebao.claim.ClaimItemRepository;
import com.hebao.claim.ClaimMessage;
import com.hebao.claim.ExpenseClaim;
import com.hebao.claim.ExpenseClaimRepository;
import com.hebao.claim.InvoiceRecord;
import com.hebao.claim.InvoiceRecordRepository;
import com.hebao.claim.OperationLog;
import com.hebao.claim.OperationLogRepository;
import com.hebao.claim.RiskHitRecord;
import com.hebao.claim.RiskHitRepository;
import com.hebao.common.HebaoMetrics;
import com.hebao.common.RedisLockService;
import com.hebao.common.TraceIdFilter;
import com.hebao.config.MinioProperties;
import com.hebao.notify.NotificationService;
import com.hebao.risk.RiskAuditSnapshotDocument;
import com.hebao.risk.RiskAuditSnapshotRepository;
import com.hebao.risk.RiskContextService;
import com.hebao.risk.RiskEngine;
import com.hebao.risk.RiskLevel;
import com.hebao.user.AppUser;
import com.hebao.user.AppUserRepository;
import com.hebao.wallet.InvoiceWalletService;
import io.minio.GetObjectArgs;
import io.minio.MinioClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.io.InputStream;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Service
public class RecognitionService {

    private static final Logger log = LoggerFactory.getLogger(RecognitionService.class);

    private final HybridInvoiceExtractor invoiceExtractor;
    private final RecognitionProperties recognitionProperties;
    private final ExpenseClaimRepository expenseClaimRepository;
    private final ClaimItemRepository claimItemRepository;
    private final InvoiceRecordRepository invoiceRecordRepository;
    private final RiskHitRepository riskHitRepository;
    private final OperationLogRepository operationLogRepository;
    private final MinioClient minioClient;
    private final MinioProperties minioProperties;
    private final InvoiceRecognitionRepository invoiceRecognitionRepository;
    private final RiskAuditSnapshotRepository riskAuditSnapshotRepository;
    private final NotificationService notificationService;
    private final ClaimEventPublisher claimEventPublisher;
    private final AppUserRepository appUserRepository;
    private final RiskContextService riskContextService;
    private final RedisLockService redisLockService;
    private final DepartmentBudgetService departmentBudgetService;
    private final ApprovalFlowService approvalFlowService;
    private final HebaoMetrics hebaoMetrics;
    private final RecognitionCacheService recognitionCacheService;
    private final InvoiceWalletService invoiceWalletService;
    private RecognitionService self;

    @Autowired
    public void setSelf(@Lazy RecognitionService self) {
        this.self = self;
    }

    public RecognitionService(
            HybridInvoiceExtractor invoiceExtractor,
            RecognitionProperties recognitionProperties,
            ExpenseClaimRepository expenseClaimRepository,
            ClaimItemRepository claimItemRepository,
            InvoiceRecordRepository invoiceRecordRepository,
            RiskHitRepository riskHitRepository,
            OperationLogRepository operationLogRepository,
            MinioClient minioClient,
            MinioProperties minioProperties,
            InvoiceRecognitionRepository invoiceRecognitionRepository,
            RiskAuditSnapshotRepository riskAuditSnapshotRepository,
            NotificationService notificationService,
            ClaimEventPublisher claimEventPublisher,
            AppUserRepository appUserRepository,
            RiskContextService riskContextService,
            RedisLockService redisLockService,
            DepartmentBudgetService departmentBudgetService,
            ApprovalFlowService approvalFlowService,
            HebaoMetrics hebaoMetrics,
            RecognitionCacheService recognitionCacheService,
            InvoiceWalletService invoiceWalletService
    ) {
        this.invoiceExtractor = invoiceExtractor;
        this.recognitionProperties = recognitionProperties;
        this.expenseClaimRepository = expenseClaimRepository;
        this.claimItemRepository = claimItemRepository;
        this.invoiceRecordRepository = invoiceRecordRepository;
        this.riskHitRepository = riskHitRepository;
        this.operationLogRepository = operationLogRepository;
        this.minioClient = minioClient;
        this.minioProperties = minioProperties;
        this.invoiceRecognitionRepository = invoiceRecognitionRepository;
        this.riskAuditSnapshotRepository = riskAuditSnapshotRepository;
        this.notificationService = notificationService;
        this.claimEventPublisher = claimEventPublisher;
        this.appUserRepository = appUserRepository;
        this.riskContextService = riskContextService;
        this.redisLockService = redisLockService;
        this.departmentBudgetService = departmentBudgetService;
        this.approvalFlowService = approvalFlowService;
        this.hebaoMetrics = hebaoMetrics;
        this.recognitionCacheService = recognitionCacheService;
        this.invoiceWalletService = invoiceWalletService;
    }

    public void recognize(Long claimId) {
        boolean acquired = redisLockService.executeWithLock(
                "lock:claim:recognize:" + claimId,
                Duration.ofMinutes(3),
                () -> doRecognize(claimId)
        );
        if (!acquired) {
            log.info("报销单正在识别中，跳过重复调度 claimId={}", claimId);
        }
    }

    private void doRecognize(Long claimId) {
        ExpenseClaim claim = expenseClaimRepository.findById(claimId).orElse(null);
        if (claim == null || !ExpenseClaim.RECOGNIZING.equals(claim.getStatus())) {
            return;
        }
        List<InvoiceRecord> invoices = invoiceRecordRepository.findByClaimId(claimId);
        try {
            List<ExtractedInvoice> extracted = extractAll(invoices);
            if (!recognitionProperties.live() && claim.getReason() != null && claim.getReason().contains("转人工")) {
                extracted = extracted.stream()
                        .map(item -> new ExtractedInvoice(
                                item.invoiceId(),
                                withDemoManualTotal(item.extraction()),
                                item.sourceMode(),
                                item.durationMs()
                        ))
                        .toList();
            }
            List<String> extractedSellers = extracted.stream()
                    .map(it -> it.extraction().sellerName())
                    .filter(Objects::nonNull)
                    .distinct()
                    .toList();
            // 在进入 FOR UPDATE 行锁事务之前完成 R011 LLM HTTP 语义分析
            RiskContextService.PrecomputedSemantic precomputedSemantic =
                    riskContextService.precomputeSemanticOutsideTx(claim, extractedSellers);

            ApplyResult result = self.apply(claimId, extracted, precomputedSemantic);
            if (!result.recognitions().isEmpty()) {
                try {
                    invoiceRecognitionRepository.saveAll(result.recognitions());
                } catch (Exception mongoEx) {
                    log.warn("写入 MongoDB 识票记录失败（MySQL 已提交）claimId={}: {}", claimId, mongoEx.getMessage());
                }
            }
            if (result.auditSnapshot() != null) {
                try {
                    riskAuditSnapshotRepository.save(result.auditSnapshot());
                } catch (Exception mongoEx) {
                    log.warn("写入 MongoDB 风控快照失败（MySQL 已提交）claimId={}: {}", claimId, mongoEx.getMessage());
                }
            }
        } catch (StateChangedException ignored) {
            // 超时处理已经改了状态，这次识别结果不能写入。
        } catch (DataIntegrityViolationException exception) {
            if (isDuplicateInvoiceConstraint(exception)) {
                self.rejectDuplicate(claimId);
            } else {
                log.error("识票落库发生非唯一键数据约束异常 claimId={}", claimId, exception);
                saveFailureRecognitionDoc(claimId, exception.getMessage());
                self.markFailure(claimId, "识别数据校验异常，已转财务人工复核", "PROCESS_FAILED");
            }
        } catch (RecognitionException exception) {
            if (exception.isTransientFailure()) {
                log.warn("识票遇到瞬态异常，抛出触发 Spring Retry 指数退避重试 claimId={}: {}",
                        claimId, exception.getMessage());
                throw exception;
            }
            saveFailureRecognitionDoc(claimId, exception.getMessage());
            self.markFailure(claimId, "识别/系统处理异常", "PROCESS_FAILED");
        } catch (RuntimeException exception) {
            log.error("识票处理发生未预期异常 claimId={}", claimId, exception);
            saveFailureRecognitionDoc(claimId, exception.getMessage());
            self.markFailure(claimId, "识别/系统处理异常", "PROCESS_FAILED");
        }
    }

    /**
     * 当 Spring Retry 指数退避重试耗尽并投入 q.recognize.dlq 后触发：记录 MongoDB 失败审计并将单据转财务兜底。
     */
    public void onDlqExhausted(ClaimMessage message, Throwable cause) {
        Long claimId = message.claimId();
        String errMsg = cause == null ? "识票重试耗尽转入死信队列" : cause.getMessage();
        saveFailureRecognitionDoc(claimId, errMsg);
        self.markFailure(claimId, "识票服务重试耗尽已转入死信队列，待财务人工核验", "RECOGNITION_FAILED");
    }

    /**
     * 死信队列重放前置自愈：若单据因识票异常暂挂于 PENDING_FINANCE 且财务尚未人工确认票面，则安全重置回 RECOGNIZING 重新执行自动识票。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean prepareForDlqReplay(Long claimId) {
        if (claimId == null) {
            return false;
        }
        ExpenseClaim claim = expenseClaimRepository.lockById(claimId).orElse(null);
        if (claim == null) {
            return false;
        }
        if (ExpenseClaim.RECOGNIZING.equals(claim.getStatus())) {
            return true;
        }
        if (!ExpenseClaim.PENDING_FINANCE.equals(claim.getStatus())) {
            return false;
        }
        List<InvoiceRecord> invoices = invoiceRecordRepository.lockByClaimId(claimId);
        if (invoices.stream().anyMatch(InvoiceRecord::isConfirmed)) {
            return false;
        }
        invoices.forEach(InvoiceRecord::clearOccupy);
        claim.moveTo(ExpenseClaim.RECOGNIZING, null);
        operationLogRepository.save(OperationLog.of(claimId, null, "DLQ_REPLAY", "死信队列原路由重放，重新触发自动识票"));
        hebaoMetrics.recordStatusTransition(claim.getStatus());
        return true;
    }

    private void saveFailureRecognitionDoc(Long claimId, String errorMessage) {
        try {
            String mode = recognitionProperties.live() ? "live-vlm" : "mock";
            String model = recognitionProperties.live() ? recognitionProperties.model() : "mock";
            invoiceRecognitionRepository.save(InvoiceRecognitionDocument.failure(
                    claimId,
                    model,
                    mode,
                    MDC.get(TraceIdFilter.MDC_KEY),
                    errorMessage
            ));
        } catch (Exception ignored) {
        }
    }

    public static boolean isDuplicateInvoiceConstraint(Throwable throwable) {
        Throwable cursor = throwable;
        int depth = 0;
        while (cursor != null && depth++ < 10) {
            String msg = cursor.getMessage();
            if (msg != null) {
                String lower = msg.toLowerCase(Locale.ROOT);
                if (lower.contains("uk_invoice_occupy") || lower.contains("uk_invoice_sha_occupy")) {
                    return true;
                }
            }
            cursor = cursor.getCause();
        }
        return false;
    }

    public void timeout(Long claimId) {
        timeout(claimId, null);
    }

    public void timeout(Long claimId, Instant messageCreatedAt) {
        self.markTimeout(claimId, messageCreatedAt);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markTimeout(Long claimId, Instant messageCreatedAt) {
        ExpenseClaim claim = expenseClaimRepository.lockById(claimId).orElse(null);
        if (claim == null || !ExpenseClaim.RECOGNIZING.equals(claim.getStatus())) {
            return;
        }
        // 若单据在旧延迟超时消息发出后被重新触发识票（retryRecognition / DLQ 重放），updatedAt 会推进，忽略旧超时消息防误杀
        if (messageCreatedAt != null && claim.getUpdatedAt() != null
                && messageCreatedAt.isBefore(claim.getUpdatedAt().minusSeconds(1))) {
            log.info("忽略已过期的旧识票超时消息 claimId={} msgAt={} claimUpdatedAt={}",
                    claimId, messageCreatedAt, claim.getUpdatedAt());
            return;
        }
        claim.moveTo(ExpenseClaim.PENDING_FINANCE, "识别超时");
        operationLogRepository.save(OperationLog.of(claimId, null, "RECOGNITION_TIMEOUT", "识别超时"));
        notifyFinance(claim, "识别超时");
        hebaoMetrics.recordStatusTransition(claim.getStatus());
        notificationService.pushClaimUpdated(claim.getUserId(), claimId, claim.getClaimNo(), claim.getStatus(), "识别超时");
        notificationService.pushClaimUpdatedToFinance(claimId, claim.getClaimNo(), claim.getStatus(), "识别超时");
    }

    private static InvoiceExtraction withDemoManualTotal(InvoiceExtraction source) {
        return new InvoiceExtraction(
                source.invoiceCode(),
                source.invoiceNumber(),
                source.invoiceDate(),
                source.sellerName(),
                source.sellerTaxNo(),
                source.buyerName(),
                source.buyerTaxNo(),
                new BigDecimal("216.98"),
                new BigDecimal("13.02"),
                new BigDecimal("230.00"),
                source.rawResponse(),
                source.tamperRiskScore(),
                source.tamperNotes()
        );
    }

    private List<ExtractedInvoice> extractAll(List<InvoiceRecord> invoices) {
        if (invoices.isEmpty()) {
            return List.of();
        }
        Map<String, String> parentMdc = MDC.getCopyOfContextMap();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<CompletableFuture<ExtractedInvoice>> futures = invoices.stream()
                    .map(invoice -> CompletableFuture.supplyAsync(() -> {
                        if (parentMdc != null) {
                            MDC.setContextMap(parentMdc);
                        }
                        long start = System.currentTimeMillis();
                        try {
                            var cached = recognitionCacheService.get(invoice.getFileSha256());
                            if (cached.isPresent()) {
                                long elapsed = System.currentTimeMillis() - start;
                                String mode = "cache:" + cached.get().sourceMode();
                                hebaoMetrics.recordRecognitionDuration(mode, elapsed);
                                return new ExtractedInvoice(invoice.getId(), cached.get().extraction(), mode, elapsed);
                            }
                            byte[] bytes = readObject(invoice.getFileObjectKey());
                            HybridInvoiceExtractor.ExtractionResult result = invoiceExtractor.extractWithSource(bytes, invoice.getContentType());
                            recognitionCacheService.put(invoice.getFileSha256(), result.extraction(), result.sourceMode());
                            long elapsed = System.currentTimeMillis() - start;
                            hebaoMetrics.recordRecognitionDuration(result.sourceMode(), elapsed);
                            return new ExtractedInvoice(invoice.getId(), result.extraction(), result.sourceMode(), elapsed);
                        } finally {
                            MDC.clear();
                        }
                    }, executor))
                    .toList();

            List<ExtractedInvoice> extracted = new ArrayList<>(futures.size());
            for (CompletableFuture<ExtractedInvoice> future : futures) {
                try {
                    extracted.add(future.join());
                } catch (CompletionException exception) {
                    Throwable cause = exception.getCause();
                    if (cause instanceof RecognitionException recognitionException) {
                        throw recognitionException;
                    }
                    if (cause instanceof RuntimeException runtimeException) {
                        throw runtimeException;
                    }
                    throw new RecognitionException("并行识票异常", false, cause);
                }
            }
            return extracted;
        }
    }

    @Transactional
    public ApplyResult apply(
            Long claimId,
            List<ExtractedInvoice> extracted,
            RiskContextService.PrecomputedSemantic precomputedSemantic
    ) {
        ExpenseClaim claim = expenseClaimRepository.lockById(claimId)
                .orElseThrow(StateChangedException::new);
        if (!ExpenseClaim.RECOGNIZING.equals(claim.getStatus())) {
            throw new StateChangedException();
        }
        List<InvoiceRecord> invoices = invoiceRecordRepository.lockByClaimId(claimId);
        Map<Long, ExtractedInvoice> byId = new HashMap<>();
        for (ExtractedInvoice item : extracted) {
            byId.put(item.invoiceId(), item);
        }
        for (InvoiceRecord invoice : invoices) {
            ExtractedInvoice item = byId.get(invoice.getId());
            if (item == null) {
                continue;
            }
            InvoiceExtraction extraction = item.extraction();
            invoice.applyRecognition(new InvoiceRecord.RecognitionFields(
                    extraction.invoiceCode(),
                    extraction.invoiceNumber(),
                    extraction.invoiceDate(),
                    extraction.sellerName(),
                    extraction.sellerTaxNo(),
                    extraction.buyerName(),
                    extraction.buyerTaxNo(),
                    extraction.amount(),
                    extraction.tax(),
                    extraction.total()
            ), normalized(extraction, invoice.getFileSha256()));
            invoice.applyTamper(extraction.tamperRiskScore(), extraction.tamperNotes());
        }

        RiskContextService.EvaluationResult evaluation = riskContextService.evaluateClaim(
                claim, invoices, false, "AUTO_RECOGNIZE", precomputedSemantic
        );
        RiskEngine.Outcome outcome = evaluation.outcome();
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

        AppUser owner = appUserRepository.findById(claim.getUserId()).orElse(null);
        Long deptId = owner == null ? null : owner.getDepartmentId();
        List<ClaimItem> claimItems = claimItemRepository.findByClaimIdOrderByIdAsc(claimId);
        ApprovalFlowService.MatchedFlow flow = approvalFlowService.matchForClaim(
                deptId, claim.getExpenseTypeId(), claim.getClaimAmount(), claimItems
        );
        boolean overBudget = departmentBudgetService.isOverBudget(claim.getUserId(), claim.getBudgetMonth());

        if (outcome.level() == RiskLevel.REJECT) {
            invoices.forEach(InvoiceRecord::clearOccupy);
            invoiceWalletService.releaseForClaim(claimId);
            departmentBudgetService.releaseForClaim(claim);
            claim.moveTo(ExpenseClaim.REJECTED, firstMessage(outcome));
            operationLogRepository.save(OperationLog.of(claimId, null, "AUTO_REJECT", firstMessage(outcome)));
            notificationService.notifyUser(claim.getUserId(), claimId, "报销单 " + claim.getClaimNo() + " 未通过自动风控校验");
        } else if (outcome.level() == RiskLevel.MANUAL || flow.requireFinanceReview() || overBudget) {
            occupy(invoices);
            String reason = firstMessage(outcome);
            if (reason == null) {
                reason = overBudget
                        ? "部门本月预算已超支，转财务复核"
                        : "命中审批流「" + flow.flowName() + "」，需财务复核";
            }
            claim.moveTo(ExpenseClaim.PENDING_FINANCE, reason);
            operationLogRepository.save(OperationLog.of(claimId, null, "TO_FINANCE", reason));
            notifyFinance(claim, "待财务确认：" + reason);
            notificationService.pushClaimUpdatedToFinance(claimId, claim.getClaimNo(), claim.getStatus(), reason);
        } else {
            invoices.forEach(InvoiceRecord::copyRecognizedToConfirmed);
            occupy(invoices);
            claim.moveTo(ExpenseClaim.PENDING_MANAGER, null);
            if (owner != null) {
                claim.assignApprover(owner.getManagerId(), 1);
                notificationService.notifyUser(owner.getManagerId(), claimId, "报销单 " + claim.getClaimNo() + " 待你审批");
                if (owner.getManagerId() != null) {
                    notificationService.pushClaimUpdated(owner.getManagerId(), claimId, claim.getClaimNo(), claim.getStatus(), "待你审批");
                }
            }
            operationLogRepository.save(OperationLog.of(claimId, null, "RECOGNIZED", null));
        }
        hebaoMetrics.recordStatusTransition(claim.getStatus());
        notificationService.pushClaimUpdated(claim.getUserId(), claimId, claim.getClaimNo(), claim.getStatus(), claim.getRejectReason());

        String traceId = MDC.get(TraceIdFilter.MDC_KEY);
        List<InvoiceRecognitionDocument> docs = invoices.stream()
                .filter(invoice -> byId.containsKey(invoice.getId()))
                .map(invoice -> {
                    ExtractedInvoice item = byId.get(invoice.getId());
                    String modelName = item.sourceMode().contains("live-vlm") || item.sourceMode().contains("vlm")
                            ? recognitionProperties.model()
                            : item.sourceMode();
                    return InvoiceRecognitionDocument.create(
                            invoice.getId(),
                            claimId,
                            modelName,
                            item.sourceMode(),
                            traceId,
                            item.durationMs(),
                            item.extraction()
                    );
                })
                .toList();
        return new ApplyResult(docs, evaluation.snapshot());
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void rejectDuplicate(Long claimId) {
        ExpenseClaim claim = expenseClaimRepository.lockById(claimId).orElse(null);
        if (claim == null || !ExpenseClaim.RECOGNIZING.equals(claim.getStatus())) {
            return;
        }
        invoiceRecordRepository.lockByClaimId(claimId).forEach(InvoiceRecord::clearOccupy);
        invoiceWalletService.releaseForClaim(claimId);
        departmentBudgetService.releaseForClaim(claim);
        String message = "重复报销：该发票已被其他报销单占用";
        riskHitRepository.deleteByClaimId(claimId);
        riskHitRepository.save(RiskHitRecord.create(claimId, null, "R001", RiskLevel.REJECT, message));
        claim.updateRiskSummary(60, RiskLevel.REJECT.name());
        claim.moveTo(ExpenseClaim.REJECTED, message);
        operationLogRepository.save(OperationLog.of(claimId, null, "AUTO_REJECT", message));
        hebaoMetrics.recordStatusTransition(claim.getStatus());
        notificationService.pushClaimUpdated(claim.getUserId(), claimId, claim.getClaimNo(), claim.getStatus(), message);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markFailure(Long claimId, String reason, String action) {
        ExpenseClaim claim = expenseClaimRepository.lockById(claimId).orElse(null);
        if (claim == null || !ExpenseClaim.RECOGNIZING.equals(claim.getStatus())) {
            return;
        }
        claim.moveTo(ExpenseClaim.PENDING_FINANCE, reason);
        operationLogRepository.save(OperationLog.of(claimId, null, action, reason));
        notifyFinance(claim, reason);
        hebaoMetrics.recordStatusTransition(claim.getStatus());
        notificationService.pushClaimUpdated(claim.getUserId(), claimId, claim.getClaimNo(), claim.getStatus(), reason);
        notificationService.pushClaimUpdatedToFinance(claimId, claim.getClaimNo(), claim.getStatus(), reason);
    }

    @Transactional
    public void remindFinance(Long claimId) {
        ExpenseClaim claim = expenseClaimRepository.findById(claimId).orElse(null);
        if (claim != null && ExpenseClaim.PENDING_FINANCE.equals(claim.getStatus())) {
            notificationService.notifyFinance(claimId, "报销单 " + claim.getClaimNo() + " 超过 24 小时仍未处理");
        }
    }

    private void notifyFinance(ExpenseClaim claim, String reason) {
        notificationService.notifyFinance(claim.getId(), "报销单 " + claim.getClaimNo() + " " + reason);
        // 在当前业务事务内原子写入 Outbox，再由 OutboxRelayService 事务后异步提交有界虚拟线程投递
        claimEventPublisher.publishFinanceRemind(claim.getId());
    }

    private void occupy(List<InvoiceRecord> invoices) {
        invoices.forEach(InvoiceRecord::markOccupied);
    }

    private byte[] readObject(String objectKey) {
        try (InputStream input = minioClient.getObject(GetObjectArgs.builder()
                .bucket(minioProperties.bucket())
                .object(objectKey)
                .build())) {
            return input.readAllBytes();
        } catch (Exception exception) {
            throw new RecognitionException("读取发票文件失败", false, exception);
        }
    }

    private static String normalized(InvoiceExtraction extraction, String sha256) {
        if (extraction.invoiceNumber() != null && !extraction.invoiceNumber().isBlank()) {
            String code = extraction.invoiceCode() == null ? "" : extraction.invoiceCode().trim();
            String combined = code + "#" + extraction.invoiceNumber().trim();
            return combined.length() > 160 ? combined.substring(0, 160) : combined;
        }
        return "hash:" + sha256;
    }

    private static String firstMessage(RiskEngine.Outcome outcome) {
        return outcome.hits().isEmpty() ? null : outcome.hits().get(0).message();
    }

    public record ExtractedInvoice(Long invoiceId, InvoiceExtraction extraction, String sourceMode, long durationMs) {
    }

    public record ApplyResult(
            List<InvoiceRecognitionDocument> recognitions,
            RiskAuditSnapshotDocument auditSnapshot
    ) {
    }
}

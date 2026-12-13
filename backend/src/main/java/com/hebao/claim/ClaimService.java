package com.hebao.claim;

import com.hebao.admin.Department;
import com.hebao.admin.DepartmentBudget;
import com.hebao.admin.DepartmentBudgetRepository;
import com.hebao.admin.DepartmentBudgetService;
import com.hebao.admin.DepartmentRepository;
import com.hebao.common.BusinessException;
import com.hebao.common.DataMaskingUtil;
import com.hebao.common.HebaoMetrics;
import com.hebao.common.RedisRateLimiter;
import com.hebao.file.ArchiveVoucherService;
import com.hebao.file.FileStorageService;
import com.hebao.file.UploadedFile;
import com.hebao.file.UploadedFileRepository;
import com.hebao.recognition.InvoiceRecognitionDocument;
import com.hebao.recognition.InvoiceRecognitionRepository;
import com.hebao.risk.AiAssistantService;
import com.hebao.risk.RiskAuditSnapshotDocument;
import com.hebao.risk.RiskAuditSnapshotRepository;
import com.hebao.user.AppUser;
import com.hebao.user.AppUserRepository;
import com.hebao.user.CurrentUser;
import com.hebao.user.Role;
import com.hebao.wallet.InvoiceWalletService;
import com.hebao.recognition.InvoiceExtraction;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class ClaimService {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter CSV_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(SHANGHAI);

    private final CurrentUser currentUser;
    private final ExpenseTypeRepository expenseTypeRepository;
    private final ExpenseClaimRepository expenseClaimRepository;
    private final ClaimItemRepository claimItemRepository;
    private final InvoiceRecordRepository invoiceRecordRepository;
    private final OperationLogRepository operationLogRepository;
    private final UploadedFileRepository uploadedFileRepository;
    private final AppUserRepository appUserRepository;
    private final DepartmentRepository departmentRepository;
    private final ClaimNumberService claimNumberService;
    private final ClaimEventPublisher claimEventPublisher;
    private final StringRedisTemplate redis;
    private final RedisRateLimiter rateLimiter;
    private final RiskHitRepository riskHitRepository;
    private final FileStorageService fileStorageService;
    private final InvoiceRecognitionRepository invoiceRecognitionRepository;
    private final RiskAuditSnapshotRepository riskAuditSnapshotRepository;
    private final DepartmentBudgetService departmentBudgetService;
    private final DepartmentBudgetRepository departmentBudgetRepository;
    private final ArchiveVoucherService archiveVoucherService;
    private final AiAssistantService aiAssistantService;
    private final InvoiceWalletService invoiceWalletService;
    private final HebaoMetrics hebaoMetrics;
    private final TransactionTemplate txTemplate;

    public ClaimService(
            CurrentUser currentUser,
            ExpenseTypeRepository expenseTypeRepository,
            ExpenseClaimRepository expenseClaimRepository,
            ClaimItemRepository claimItemRepository,
            InvoiceRecordRepository invoiceRecordRepository,
            OperationLogRepository operationLogRepository,
            UploadedFileRepository uploadedFileRepository,
            AppUserRepository appUserRepository,
            DepartmentRepository departmentRepository,
            ClaimNumberService claimNumberService,
            ClaimEventPublisher claimEventPublisher,
            StringRedisTemplate redis,
            RedisRateLimiter rateLimiter,
            RiskHitRepository riskHitRepository,
            FileStorageService fileStorageService,
            InvoiceRecognitionRepository invoiceRecognitionRepository,
            RiskAuditSnapshotRepository riskAuditSnapshotRepository,
            DepartmentBudgetService departmentBudgetService,
            DepartmentBudgetRepository departmentBudgetRepository,
            ArchiveVoucherService archiveVoucherService,
            AiAssistantService aiAssistantService,
            InvoiceWalletService invoiceWalletService,
            HebaoMetrics hebaoMetrics,
            PlatformTransactionManager transactionManager
    ) {
        this.currentUser = currentUser;
        this.expenseTypeRepository = expenseTypeRepository;
        this.expenseClaimRepository = expenseClaimRepository;
        this.claimItemRepository = claimItemRepository;
        this.invoiceRecordRepository = invoiceRecordRepository;
        this.operationLogRepository = operationLogRepository;
        this.uploadedFileRepository = uploadedFileRepository;
        this.appUserRepository = appUserRepository;
        this.departmentRepository = departmentRepository;
        this.claimNumberService = claimNumberService;
        this.claimEventPublisher = claimEventPublisher;
        this.redis = redis;
        this.rateLimiter = rateLimiter;
        this.riskHitRepository = riskHitRepository;
        this.fileStorageService = fileStorageService;
        this.invoiceRecognitionRepository = invoiceRecognitionRepository;
        this.riskAuditSnapshotRepository = riskAuditSnapshotRepository;
        this.departmentBudgetService = departmentBudgetService;
        this.departmentBudgetRepository = departmentBudgetRepository;
        this.archiveVoucherService = archiveVoucherService;
        this.aiAssistantService = aiAssistantService;
        this.invoiceWalletService = invoiceWalletService;
        this.hebaoMetrics = hebaoMetrics;
        this.txTemplate = new TransactionTemplate(transactionManager);
    }

    public ClaimCreated create(@Valid CreateClaimRequest request) {
        AppUser user = currentUser.require();
        if (!CurrentUser.canSubmit(user)) {
            throw new BusinessException(403, "当前账号不能提交报销单");
        }
        String idempKey = request.idempotencyKey() == null || request.idempotencyKey().isBlank()
                ? null
                : request.idempotencyKey().trim();
        if (idempKey != null) {
            var existing = expenseClaimRepository.findByUserIdAndIdempotencyKey(user.getId(), idempKey);
            if (existing.isPresent()) {
                ExpenseClaim found = existing.get();
                return new ClaimCreated(found.getId(), found.getClaimNo(), found.getStatus());
            }
        }
        // 1. 先执行纯参数与费用类型校验，避免无效表单提前消耗 10 秒提单防抖窗口
        List<ClaimItemInput> itemInputs = request.items();
        Long primaryTypeId = request.expenseTypeId();
        if (itemInputs != null && !itemInputs.isEmpty()) {
            BigDecimal itemsSum = itemInputs.stream()
                    .map(ClaimItemInput::amount)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            if (itemsSum.compareTo(request.claimAmount()) != 0) {
                throw new BusinessException(400, "多明细金额之和必须等于报销总金额");
            }
            if (primaryTypeId == null) {
                primaryTypeId = itemInputs.get(0).expenseTypeId();
            }
        }
        if (primaryTypeId == null) {
            throw new BusinessException(400, "请选择费用类型");
        }

        ExpenseType expenseType = expenseTypeRepository.findById(primaryTypeId)
                .filter(ExpenseType::isEnabled)
                .orElseThrow(() -> new BusinessException(400, "费用类型不存在"));

        if (itemInputs != null && !itemInputs.isEmpty()) {
            for (ClaimItemInput itemInput : itemInputs) {
                expenseTypeRepository.findById(itemInput.expenseTypeId())
                        .filter(ExpenseType::isEnabled)
                        .orElseThrow(() -> new BusinessException(400, "明细费用类型不存在"));
            }
        }

        List<Long> fileIds = new ArrayList<>(new LinkedHashSet<>(request.fileIds()));
        if (fileIds.size() != request.fileIds().size()) {
            throw new BusinessException(400, "同一张报销单不能重复选择同一个文件");
        }

        // 2. 若上一笔有效提单仍在防抖冷却期内，立即拦截重复连点
        String debounceKey = "submit:debounce:" + user.getId();
        if (Boolean.TRUE.equals(redis.hasKey(debounceKey))) {
            throw new BusinessException(400, "请勿频繁提交");
        }

        List<UploadedFile> files = uploadedFileRepository.findByIdInAndUploaderIdAndClaimIdIsNull(fileIds, user.getId());
        if (files.size() != fileIds.size()) {
            throw new BusinessException(400, "文件不存在或已使用");
        }

        // 3. 事务外确保当月部门预算行已初始化（零长事务持锁、零跨月并发死锁）
        if (user.getDepartmentId() != null) {
            departmentBudgetService.ensureDepartmentMonthInitialized(
                    user.getDepartmentId(),
                    YearMonth.now(SHANGHAI).toString()
            );
        }

        // 4. 参数与文件均合法后再原子加防抖锁 + 滑动窗口限流，若后续事务回滚则自动释放防抖锁
        Boolean first = redis.opsForValue().setIfAbsent(debounceKey, "1", Duration.ofSeconds(10));
        if (!Boolean.TRUE.equals(first)) {
            throw new BusinessException(400, "请勿频繁提交");
        }
        try {
            rateLimiter.checkLimit("rate:claim:submit:" + user.getId(), 10, 60);
            String claimNo = claimNumberService.next();
            return txTemplate.execute(status -> {
                ExpenseClaim claim = expenseClaimRepository.save(ExpenseClaim.create(
                        claimNo,
                        user.getId(),
                        expenseType.getId(),
                        request.reason().trim(),
                        request.claimAmount(),
                        idempKey
                ));
                departmentBudgetService.freezeForClaim(claim, user.getDepartmentId());
                expenseClaimRepository.save(claim);

                if (itemInputs != null && !itemInputs.isEmpty()) {
                    for (ClaimItemInput itemInput : itemInputs) {
                        claimItemRepository.save(ClaimItem.create(
                                claim.getId(),
                                itemInput.expenseTypeId(),
                                itemInput.amount(),
                                itemInput.description() == null ? request.reason().trim() : itemInput.description().trim(),
                                itemInput.occurredDate()
                        ));
                    }
                } else {
                    claimItemRepository.save(ClaimItem.create(
                            claim.getId(),
                            expenseType.getId(),
                            request.claimAmount(),
                            request.reason().trim(),
                            LocalDate.now(SHANGHAI)
                    ));
                }

                for (UploadedFile file : files) {
                    int updated = uploadedFileRepository.attach(file.getId(), user.getId(), claim.getId());
                    if (updated != 1) {
                        throw new BusinessException(400, "文件不存在或已使用");
                    }
                    invoiceRecordRepository.save(InvoiceRecord.fromFile(
                            claim.getId(),
                            file.getObjectKey(),
                            file.getSha256(),
                            file.getContentType(),
                            file.getOriginalName()
                    ));
                }
                invoiceWalletService.markUsedByFiles(fileIds, claim.getId());
                operationLogRepository.save(OperationLog.submit(claim.getId(), user.getId()));
                hebaoMetrics.recordSubmitted(expenseType.getName());
                claimEventPublisher.publishRecognize(claim.getId());
                return new ClaimCreated(claim.getId(), claim.getClaimNo(), claim.getStatus());
            });
        } catch (RuntimeException exception) {
            try {
                redis.delete(debounceKey);
            } catch (RuntimeException ignored) {
            }
            throw exception;
        }
    }

    @Transactional
    public void retryRecognition(Long id) {
        AppUser user = currentUser.require();
        ExpenseClaim claim = expenseClaimRepository.lockById(id)
                .orElseThrow(() -> new BusinessException(404, "报销单不存在"));
        if (!claim.getUserId().equals(user.getId())) {
            throw new BusinessException(403, "只能重新识别自己的报销单");
        }
        if (!ExpenseClaim.RECOGNIZING.equals(claim.getStatus())) {
            throw new BusinessException(400, "只有识别中的报销单可以重新识别");
        }
        claim.touchUpdatedAt();
        expenseClaimRepository.save(claim);
        operationLogRepository.save(OperationLog.of(claim.getId(), user.getId(), "RETRY_RECOGNIZE", "申请人手动重新触发智能识票"));
        claimEventPublisher.publishRecognize(claim.getId());
    }

    public InvoiceStream openInvoiceStream(Long claimId, Long invoiceId) {
        InvoiceRecord invoice = requireViewableInvoice(claimId, invoiceId);
        return new InvoiceStream(
                fileStorageService.openStream(invoice.getFileObjectKey()),
                invoice.getContentType(),
                invoice.getFileSha256(),
                invoice.getFileOriginalName()
        );
    }

    public String presignedInvoiceUrl(Long claimId, Long invoiceId) {
        InvoiceRecord invoice = requireViewableInvoice(claimId, invoiceId);
        return fileStorageService.presignedUrl(invoice.getFileObjectKey(), 300);
    }

    public VoucherStream openVoucherStream(Long claimId) {
        AppUser user = currentUser.require();
        ExpenseClaim claim = expenseClaimRepository.findById(claimId)
                .orElseThrow(() -> new BusinessException(404, "报销单不存在"));
        if (!canView(user, claim)) {
            throw new BusinessException(403, "无权查看该报销单");
        }
        if (!ExpenseClaim.APPROVED.equals(claim.getStatus()) && !ExpenseClaim.PAID.equals(claim.getStatus())) {
            throw new BusinessException(400, "只有审批通过或已打款的单据支持导出归档凭证");
        }
        boolean maskSensitive = user.getRole() != Role.FINANCE && user.getRole() != Role.ADMIN;
        InputStream stream = archiveVoucherService.openVoucherStream(claim, maskSensitive);
        return new VoucherStream(stream, claim.getClaimNo() + "-voucher.pdf");
    }

    private InvoiceRecord requireViewableInvoice(Long claimId, Long invoiceId) {
        AppUser user = currentUser.require();
        ExpenseClaim claim = expenseClaimRepository.findById(claimId)
                .orElseThrow(() -> new BusinessException(404, "报销单不存在"));
        if (!canView(user, claim)) {
            throw new BusinessException(403, "无权查看该报销单");
        }
        return invoiceRecordRepository.findById(invoiceId)
                .filter(item -> claimId.equals(item.getClaimId()))
                .orElseThrow(() -> new BusinessException(404, "发票不存在"));
    }

    public List<ClaimSummary> list() {
        AppUser user = currentUser.require();
        Specification<ExpenseClaim> spec = buildSpec(user, null, null, null, null, false);
        List<ExpenseClaim> claims = expenseClaimRepository.findAll(
                spec,
                Sort.by(Sort.Direction.DESC, "submittedAt")
        );
        return toSummaries(claims);
    }

    public PageResult<ClaimSummary> page(
            String status,
            String riskLevel,
            Long expenseTypeId,
            String keyword,
            int page,
            int size
    ) {
        AppUser user = currentUser.require();
        int safePage = Math.max(0, page);
        int safeSize = Math.min(100, Math.max(1, size));
        Specification<ExpenseClaim> spec = buildSpec(user, status, riskLevel, expenseTypeId, keyword, true);
        Page<ExpenseClaim> result = expenseClaimRepository.findAll(
                spec,
                PageRequest.of(safePage, safeSize, Sort.by(Sort.Direction.DESC, "submittedAt"))
        );
        return new PageResult<>(
                toSummaries(result.getContent()),
                result.getTotalElements(),
                result.getTotalPages(),
                result.getNumber(),
                result.getSize()
        );
    }

    public byte[] exportCsv(String status, String riskLevel, Long expenseTypeId, String keyword) {
        AppUser user = currentUser.require();
        Specification<ExpenseClaim> spec = buildSpec(user, status, riskLevel, expenseTypeId, keyword, true);
        List<ClaimSummary> rows = toSummaries(expenseClaimRepository.findAll(
                spec,
                PageRequest.of(0, 2000, Sort.by(Sort.Direction.DESC, "submittedAt"))
        ).getContent());

        StringBuilder sb = new StringBuilder();
        sb.append('\uFEFF');
        sb.append("单号,申请人,部门,费用类型,金额,状态,风险等级,风险分,提交时间,说明\n");
        for (ClaimSummary row : rows) {
            sb.append(csvCell(row.claimNo())).append(',')
                    .append(csvCell(row.applicantName())).append(',')
                    .append(csvCell(row.departmentName())).append(',')
                    .append(csvCell(row.expenseTypeName())).append(',')
                    .append(csvCell(row.claimAmount() == null ? "" : row.claimAmount().toPlainString())).append(',')
                    .append(csvCell(row.status())).append(',')
                    .append(csvCell(row.highestRiskLevel() == null ? "PASS" : row.highestRiskLevel())).append(',')
                    .append(row.riskScore()).append(',')
                    .append(csvCell(row.submittedAt() == null ? "" : CSV_TIME.format(row.submittedAt()))).append(',')
                    .append(csvCell(row.rejectReason()))
                    .append('\n');
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private Specification<ExpenseClaim> buildSpec(
            AppUser user,
            String status,
            String riskLevel,
            Long expenseTypeId,
            String keyword,
            boolean fullFinanceLedger
    ) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            switch (user.getRole()) {
                case ADMIN -> {
                }
                case MANAGER -> {
                    List<Long> visible = visibleUserIdsForManager(user.getId());
                    Subquery<Long> operatedSub = query.subquery(Long.class);
                    Root<OperationLog> opRoot = operatedSub.from(OperationLog.class);
                    operatedSub.select(opRoot.get("claimId"))
                            .where(cb.equal(opRoot.get("operatorId"), user.getId()));
                    predicates.add(cb.or(
                            root.get("userId").in(visible),
                            cb.equal(root.get("currentApproverId"), user.getId()),
                            root.get("id").in(operatedSub)
                    ));
                }
                case FINANCE -> {
                    Subquery<Long> operatedSub = query.subquery(Long.class);
                    Root<OperationLog> opRoot = operatedSub.from(OperationLog.class);
                    operatedSub.select(opRoot.get("claimId"))
                            .where(cb.or(
                                    cb.equal(opRoot.get("operatorId"), user.getId()),
                                    cb.equal(opRoot.get("action"), "TO_FINANCE")
                            ));
                    List<String> financeStatuses = fullFinanceLedger
                            ? List.of(
                            ExpenseClaim.PENDING_FINANCE,
                            ExpenseClaim.PENDING_MANAGER,
                            ExpenseClaim.APPROVED,
                            ExpenseClaim.PAID,
                            ExpenseClaim.REJECTED
                    )
                            : List.of(
                            ExpenseClaim.PENDING_FINANCE,
                            ExpenseClaim.APPROVED,
                            ExpenseClaim.PAID
                    );
                    predicates.add(cb.or(
                            root.get("status").in(financeStatuses),
                            root.get("id").in(operatedSub)
                    ));
                }
                case EMPLOYEE -> predicates.add(cb.equal(root.get("userId"), user.getId()));
            }
            if (status != null && !status.isBlank()) {
                predicates.add(cb.equal(root.get("status"), status.trim()));
            }
            if (riskLevel != null && !riskLevel.isBlank()) {
                if ("PASS".equalsIgnoreCase(riskLevel.trim())) {
                    predicates.add(cb.isNull(root.get("highestRiskLevel")));
                } else {
                    predicates.add(cb.equal(root.get("highestRiskLevel"), riskLevel.trim().toUpperCase()));
                }
            }
            if (expenseTypeId != null) {
                predicates.add(cb.equal(root.get("expenseTypeId"), expenseTypeId));
            }
            if (keyword != null && !keyword.isBlank()) {
                String pattern = "%" + keyword.trim() + "%";
                predicates.add(cb.or(
                        cb.like(root.get("claimNo"), pattern),
                        cb.like(root.get("reason"), pattern)
                ));
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        };
    }

    private List<Long> visibleUserIdsForManager(Long managerId) {
        List<Long> visible = new ArrayList<>();
        visible.add(managerId);
        appUserRepository.findByManagerId(managerId).forEach(sub -> visible.add(sub.getId()));
        return visible;
    }

    public ClaimDetail detail(Long id) {
        AppUser user = currentUser.require();
        ExpenseClaim claim = expenseClaimRepository.findById(id)
                .orElseThrow(() -> new BusinessException(404, "报销单不存在"));
        if (!canView(user, claim)) {
            throw new BusinessException(403, "无权查看该报销单");
        }
        Map<Long, String> typeNames = new HashMap<>();
        expenseTypeRepository.findAll().forEach(t -> typeNames.put(t.getId(), t.getName()));
        String primaryTypeName = typeNames.getOrDefault(claim.getExpenseTypeId(), "");

        AppUser owner = appUserRepository.findById(claim.getUserId()).orElse(null);
        String applicantName = owner == null ? "" : owner.getDisplayName();
        String deptName = owner == null
                ? ""
                : departmentRepository.findById(owner.getDepartmentId()).map(Department::getName).orElse("");

        List<ClaimItemView> items = claimItemRepository.findByClaimIdOrderByIdAsc(claim.getId()).stream()
                .map(item -> new ClaimItemView(
                        item.getId(),
                        item.getExpenseTypeId(),
                        typeNames.getOrDefault(item.getExpenseTypeId(), ""),
                        item.getAmount(),
                        item.getDescription(),
                        item.getOccurredDate()
                ))
                .toList();

        boolean showRawTaxNo = user.getRole() == Role.FINANCE || user.getRole() == Role.ADMIN;
        List<InvoiceView> invoices = invoiceRecordRepository.findByClaimId(claim.getId()).stream()
                .map(invoice -> new InvoiceView(
                        invoice.getId(),
                        invoice.getContentType(),
                        invoice.getFileSha256(),
                        invoice.getFileOriginalName(),
                        invoice.getRecognizedCode(),
                        invoice.getRecognizedNumber(),
                        invoice.getRecognizedDate(),
                        invoice.getRecognizedSellerName(),
                        showRawTaxNo ? invoice.getRecognizedSellerTaxNo() : DataMaskingUtil.maskTaxNo(invoice.getRecognizedSellerTaxNo()),
                        invoice.getRecognizedBuyerName(),
                        showRawTaxNo ? invoice.getRecognizedBuyerTaxNo() : DataMaskingUtil.maskTaxNo(invoice.getRecognizedBuyerTaxNo()),
                        invoice.getRecognizedAmount(),
                        invoice.getRecognizedTax(),
                        invoice.getRecognizedTotal(),
                        invoice.getConfirmedCode(),
                        invoice.getConfirmedNumber(),
                        invoice.getConfirmedDate(),
                        invoice.getConfirmedSellerName(),
                        showRawTaxNo ? invoice.getConfirmedSellerTaxNo() : DataMaskingUtil.maskTaxNo(invoice.getConfirmedSellerTaxNo()),
                        invoice.getConfirmedBuyerName(),
                        showRawTaxNo ? invoice.getConfirmedBuyerTaxNo() : DataMaskingUtil.maskTaxNo(invoice.getConfirmedBuyerTaxNo()),
                        invoice.getConfirmedAmount(),
                        invoice.getConfirmedTax(),
                        invoice.getConfirmedTotal(),
                        invoice.isConfirmed(),
                        invoice.getOccupyFlag(),
                        invoice.getTamperRiskScore(),
                        invoice.getTamperNotes()
                ))
                .toList();

        List<HitView> hits = riskHitRepository.findByClaimId(claim.getId()).stream()
                .map(hit -> new HitView(
                        hit.getRuleCode(),
                        hit.getLevel().name(),
                        showRawTaxNo ? hit.getMessage() : DataMaskingUtil.maskEmbeddedTaxNos(hit.getMessage())
                ))
                .toList();

        List<OperationLog> rawOps = operationLogRepository.findByClaimIdOrderByCreatedAtAsc(claim.getId());
        Set<Long> userIds = new LinkedHashSet<>();
        rawOps.stream().map(OperationLog::getOperatorId).filter(opId -> opId != null).forEach(userIds::add);
        if (claim.getCurrentApproverId() != null) {
            userIds.add(claim.getCurrentApproverId());
        }
        if (claim.getPaidBy() != null) {
            userIds.add(claim.getPaidBy());
        }
        Map<Long, String> userNames = new HashMap<>();
        if (!userIds.isEmpty()) {
            appUserRepository.findAllById(userIds).forEach(u -> userNames.put(u.getId(), u.getDisplayName()));
        }

        List<OperationView> operations = rawOps.stream()
                .map(log -> new OperationView(
                        log.getAction(),
                        showRawTaxNo ? log.getDetail() : maskOperationDetail(log.getAction(), log.getDetail()),
                        log.getCreatedAt(),
                        log.getOperatorId() == null ? "系统" : userNames.getOrDefault(log.getOperatorId(), "系统")
                ))
                .toList();

        String highest = claim.getHighestRiskLevel() != null ? claim.getHighestRiskLevel() : highest(hits);
        boolean isCurrentApprover = user.getRole() == Role.MANAGER
                && ExpenseClaim.PENDING_MANAGER.equals(claim.getStatus())
                && (user.getId().equals(claim.getCurrentApproverId())
                || (claim.getCurrentApproverId() == null && owner != null && user.getId().equals(owner.getManagerId())));
        boolean canFinanceReview = user.getRole() == Role.FINANCE && ExpenseClaim.PENDING_FINANCE.equals(claim.getStatus());
        boolean canPay = user.getRole() == Role.FINANCE && ExpenseClaim.APPROVED.equals(claim.getStatus());
        boolean voucherReady = ExpenseClaim.APPROVED.equals(claim.getStatus()) || ExpenseClaim.PAID.equals(claim.getStatus());
        String maskedRejectReason = showRawTaxNo
                ? claim.getRejectReason()
                : DataMaskingUtil.maskEmbeddedTaxNos(claim.getRejectReason());
        String maskedPaymentRef = showRawTaxNo
                ? claim.getPaymentRef()
                : DataMaskingUtil.maskBankRef(claim.getPaymentRef());

        return new ClaimDetail(
                claim.getId(),
                claim.getClaimNo(),
                claim.getStatus(),
                claim.getClaimAmount(),
                claim.getExpenseTypeId(),
                primaryTypeName,
                claim.getReason(),
                claim.getSubmittedAt(),
                highest,
                claim.getRiskScore(),
                maskedRejectReason,
                claim.getUserId().equals(user.getId()),
                applicantName,
                deptName,
                claim.getApprovalStage(),
                claim.getCurrentApproverId() == null ? null : userNames.get(claim.getCurrentApproverId()),
                claim.getPaidAt(),
                claim.getPaidBy() == null ? null : userNames.get(claim.getPaidBy()),
                maskedPaymentRef,
                claim.getBudgetMonth(),
                claim.getBudgetState(),
                claim.getSemanticSummary(),
                voucherReady,
                isCurrentApprover,
                canFinanceReview,
                canPay,
                items,
                invoices,
                hits,
                operations
        );
    }

    public List<InvoiceRecognitionDocument> recognitions(Long claimId) {
        AppUser user = currentUser.require();
        ExpenseClaim claim = expenseClaimRepository.findById(claimId)
                .orElseThrow(() -> new BusinessException(404, "报销单不存在"));
        if (!canView(user, claim)) {
            throw new BusinessException(403, "无权查看该报销单");
        }
        List<InvoiceRecognitionDocument> docs = invoiceRecognitionRepository.findByClaimIdOrderByCreatedAtDesc(claimId);
        if (user.getRole() == Role.FINANCE || user.getRole() == Role.ADMIN) {
            return docs;
        }
        return docs.stream().map(ClaimService::maskRecognitionDoc).toList();
    }

    public List<RiskAuditSnapshotDocument> auditSnapshots(Long claimId) {
        AppUser user = currentUser.require();
        ExpenseClaim claim = expenseClaimRepository.findById(claimId)
                .orElseThrow(() -> new BusinessException(404, "报销单不存在"));
        if (!canView(user, claim)) {
            throw new BusinessException(403, "无权查看该报销单");
        }
        List<RiskAuditSnapshotDocument> docs = riskAuditSnapshotRepository.findByClaimIdOrderByCreatedAtDesc(claimId);
        if (user.getRole() == Role.FINANCE || user.getRole() == Role.ADMIN) {
            return docs;
        }
        return docs.stream().map(ClaimService::maskAuditSnapshotDoc).toList();
    }

    private static String maskOperationDetail(String action, String detail) {
        if (detail == null || detail.isBlank()) {
            return detail;
        }
        String result = DataMaskingUtil.maskEmbeddedTaxNos(detail);
        if ("FINANCE_PAY".equals(action) || "FINANCE_BATCH_PAY".equals(action)) {
            int idx = result.lastIndexOf('：');
            if (idx >= 0 && idx + 1 < result.length()) {
                result = result.substring(0, idx + 1) + DataMaskingUtil.maskBankRef(result.substring(idx + 1));
            }
        }
        return result;
    }

    private static InvoiceRecognitionDocument maskRecognitionDoc(InvoiceRecognitionDocument doc) {
        InvoiceExtraction ext = doc.getExtracted();
        InvoiceExtraction maskedExt = ext == null ? null : new InvoiceExtraction(
                ext.invoiceCode(),
                ext.invoiceNumber(),
                ext.invoiceDate(),
                ext.sellerName(),
                DataMaskingUtil.maskTaxNo(ext.sellerTaxNo()),
                ext.buyerName(),
                DataMaskingUtil.maskTaxNo(ext.buyerTaxNo()),
                ext.amount(),
                ext.tax(),
                ext.total(),
                DataMaskingUtil.maskEmbeddedTaxNos(ext.rawResponse()),
                ext.tamperRiskScore(),
                ext.tamperNotes()
        );
        if (!doc.isSuccess()) {
            return doc.maskedCopy(null, DataMaskingUtil.maskEmbeddedTaxNos(doc.getErrorMessage()));
        }
        return doc.maskedCopy(maskedExt, null);
    }

    private static RiskAuditSnapshotDocument maskAuditSnapshotDoc(RiskAuditSnapshotDocument doc) {
        Map<String, Object> maskedCfg = new java.util.LinkedHashMap<>();
        if (doc.getRuleConfigsSnapshot() != null) {
            doc.getRuleConfigsSnapshot().forEach((k, v) -> {
                if ("buyerTaxNo".equals(k) && v instanceof String s) {
                    maskedCfg.put(k, DataMaskingUtil.maskTaxNo(s));
                } else {
                    maskedCfg.put(k, v);
                }
            });
        }
        List<RiskAuditSnapshotDocument.InvoiceFactSnapshot> maskedFacts = doc.getInvoiceFactsSnapshot() == null
                ? List.of()
                : doc.getInvoiceFactsSnapshot().stream()
                .map(f -> new RiskAuditSnapshotDocument.InvoiceFactSnapshot(
                        f.invoiceId(),
                        f.normalizedNo(),
                        f.invoiceNumber(),
                        f.invoiceDate(),
                        DataMaskingUtil.maskTaxNo(f.sellerTaxNo()),
                        f.buyerName(),
                        DataMaskingUtil.maskTaxNo(f.buyerTaxNo()),
                        f.amount(),
                        f.tax(),
                        f.total()
                ))
                .toList();
        List<RiskAuditSnapshotDocument.HitSnapshot> maskedHits = doc.getHits() == null
                ? List.of()
                : doc.getHits().stream()
                .map(h -> new RiskAuditSnapshotDocument.HitSnapshot(
                        h.code(),
                        h.level(),
                        DataMaskingUtil.maskEmbeddedTaxNos(h.message()),
                        h.invoiceId()
                ))
                .toList();
        return doc.maskedCopy(maskedCfg, maskedFacts, maskedHits);
    }

    public AiAssistantService.AuditCopilotView aiCopilot(Long claimId) {
        AppUser user = currentUser.require();
        rateLimiter.checkLimit("rate:ai:copilot:" + user.getId(), 10, 60);
        ExpenseClaim claim = expenseClaimRepository.findById(claimId)
                .orElseThrow(() -> new BusinessException(404, "报销单不存在"));
        if (!canView(user, claim)) {
            throw new BusinessException(403, "无权查看该报销单");
        }
        ExpenseType type = expenseTypeRepository.findById(claim.getExpenseTypeId()).orElse(null);
        AppUser owner = appUserRepository.findById(claim.getUserId()).orElse(null);
        String deptName = owner == null
                ? ""
                : departmentRepository.findById(owner.getDepartmentId()).map(Department::getName).orElse("");

        List<InvoiceRecord> invoices = invoiceRecordRepository.findByClaimId(claimId);
        int maxTamper = invoices.stream().mapToInt(InvoiceRecord::getTamperRiskScore).max().orElse(0);
        List<String> sellerNames = invoices.stream()
                .map(i -> i.getConfirmedSellerName() != null ? i.getConfirmedSellerName() : i.getRecognizedSellerName())
                .filter(s -> s != null && !s.isBlank())
                .distinct()
                .toList();
        boolean showRawTaxNo = user.getRole() == Role.FINANCE || user.getRole() == Role.ADMIN;
        List<String> hits = riskHitRepository.findByClaimId(claimId).stream()
                .map(h -> {
                    String msg = showRawTaxNo ? h.getMessage() : DataMaskingUtil.maskEmbeddedTaxNos(h.getMessage());
                    return h.getRuleCode() + "(" + h.getLevel().name() + "): " + msg;
                })
                .toList();

        long histCount = 0L;
        BigDecimal histAvg = BigDecimal.ZERO;
        List<Object[]> histRows = expenseClaimRepository.userHistoryStats(
                claim.getUserId(), claim.getExpenseTypeId(), claim.getId());
        if (!histRows.isEmpty() && histRows.get(0) != null) {
            histCount = histRows.get(0)[0] instanceof Number n ? n.longValue() : 0L;
            if (histRows.get(0)[1] instanceof Number n) {
                histAvg = BigDecimal.valueOf(n.doubleValue()).setScale(2, java.math.RoundingMode.HALF_UP);
            }
        }

        double budgetUsage = 0.0;
        if (owner != null && owner.getDepartmentId() != null && claim.getBudgetMonth() != null) {
            DepartmentBudget budget = departmentBudgetRepository
                    .findByDepartmentIdAndBudgetMonth(owner.getDepartmentId(), claim.getBudgetMonth())
                    .orElse(null);
            if (budget != null && budget.getMonthlyLimit().compareTo(BigDecimal.ZERO) > 0) {
                BigDecimal used = budget.getFrozenAmount().add(budget.getSpentAmount());
                budgetUsage = used.divide(budget.getMonthlyLimit(), 4, java.math.RoundingMode.HALF_UP)
                        .multiply(new BigDecimal("100"))
                        .doubleValue();
            }
        }

        return aiAssistantService.generateAuditCopilot(new AiAssistantService.AuditCopilotInput(
                claim.getClaimNo(),
                claim.getStatus(),
                owner == null ? "" : owner.getDisplayName(),
                deptName,
                type == null ? "" : type.getName(),
                claim.getClaimAmount(),
                type == null ? null : type.getLimitAmount(),
                claim.getReason(),
                claim.getSemanticSummary(),
                claim.getRiskScore(),
                claim.getHighestRiskLevel(),
                maxTamper,
                invoices.size(),
                sellerNames,
                hits,
                histCount,
                histAvg,
                budgetUsage
        ));
    }

    public List<ClaimSummary> toSummaries(List<ExpenseClaim> claims) {
        if (claims.isEmpty()) {
            return List.of();
        }
        Map<Long, String> typeNames = new HashMap<>();
        expenseTypeRepository.findAll().forEach(type -> typeNames.put(type.getId(), type.getName()));

        Set<Long> userIds = new LinkedHashSet<>();
        claims.forEach(c -> userIds.add(c.getUserId()));
        Map<Long, AppUser> users = new HashMap<>();
        appUserRepository.findAllById(userIds).forEach(u -> users.put(u.getId(), u));

        Map<Long, String> deptNames = new HashMap<>();
        departmentRepository.findAll().forEach(d -> deptNames.put(d.getId(), d.getName()));

        boolean showRawTaxNo = canCurrentUserSeeRawTaxNo();

        return claims.stream().map(claim -> {
            AppUser owner = users.get(claim.getUserId());
            String applicantName = owner == null ? "" : owner.getDisplayName();
            String deptName = owner == null ? "" : deptNames.getOrDefault(owner.getDepartmentId(), "");
            String summaryReason = showRawTaxNo
                    ? claim.getRejectReason()
                    : DataMaskingUtil.maskEmbeddedTaxNos(claim.getRejectReason());
            return new ClaimSummary(
                    claim.getId(),
                    claim.getClaimNo(),
                    claim.getStatus(),
                    claim.getClaimAmount(),
                    typeNames.getOrDefault(claim.getExpenseTypeId(), ""),
                    claim.getSubmittedAt(),
                    claim.getHighestRiskLevel(),
                    summaryReason,
                    claim.getRiskScore(),
                    applicantName,
                    deptName,
                    claim.getApprovalStage(),
                    claim.getPaidAt()
            );
        }).toList();
    }

    private boolean canCurrentUserSeeRawTaxNo() {
        try {
            AppUser viewer = currentUser.require();
            return viewer.getRole() == Role.FINANCE || viewer.getRole() == Role.ADMIN;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private boolean canView(AppUser user, ExpenseClaim claim) {
        if (user.getRole() == Role.ADMIN) {
            return true;
        }
        if (claim.getUserId().equals(user.getId())) {
            return user.getRole() != Role.FINANCE;
        }
        if (user.getRole() == Role.MANAGER) {
            if (user.getId().equals(claim.getCurrentApproverId())) {
                return true;
            }
            if (appUserRepository.findById(claim.getUserId())
                    .map(owner -> user.getId().equals(owner.getManagerId()))
                    .orElse(false)) {
                return true;
            }
            return operationLogRepository.existsByClaimIdAndOperatorId(claim.getId(), user.getId());
        }
        if (user.getRole() == Role.FINANCE) {
            String status = claim.getStatus();
            if (ExpenseClaim.PENDING_FINANCE.equals(status)
                    || ExpenseClaim.PENDING_MANAGER.equals(status)
                    || ExpenseClaim.APPROVED.equals(status)
                    || ExpenseClaim.PAID.equals(status)
                    || ExpenseClaim.REJECTED.equals(status)) {
                return true;
            }
            return operationLogRepository.existsByClaimIdAndOperatorId(claim.getId(), user.getId())
                    || operationLogRepository.existsByClaimIdAndAction(claim.getId(), "TO_FINANCE");
        }
        return false;
    }

    private static String highest(List<HitView> hits) {
        if (hits.stream().anyMatch(hit -> "REJECT".equals(hit.level()))) {
            return "REJECT";
        }
        if (hits.stream().anyMatch(hit -> "MANUAL".equals(hit.level()))) {
            return "MANUAL";
        }
        return null;
    }

    private static String csvCell(String raw) {
        if (raw == null) {
            return "";
        }
        String value = raw;
        if (!value.isEmpty()) {
            char first = value.charAt(0);
            if (first == '=' || first == '+' || first == '-' || first == '@') {
                value = "'" + value;
            }
        }
        if (value.contains(",") || value.contains("\"") || value.contains("\n") || value.contains("\r")) {
            return "\"" + value.replace("\"", "\"\"") + "\"";
        }
        return value;
    }

    public record ClaimItemInput(
            @NotNull Long expenseTypeId,
            @NotNull @DecimalMin("0.01") @Digits(integer = 10, fraction = 2) BigDecimal amount,
            @Size(max = 200) String description,
            LocalDate occurredDate
    ) {
    }

    public record CreateClaimRequest(
            Long expenseTypeId,
            @Size(min = 10, max = 200) String reason,
            @NotNull @DecimalMin("0.01") @Digits(integer = 10, fraction = 2) BigDecimal claimAmount,
            @NotEmpty @Size(max = 5) List<Long> fileIds,
            @Size(max = 64) String idempotencyKey,
            @Valid List<ClaimItemInput> items
    ) {
        public CreateClaimRequest(Long expenseTypeId, String reason, BigDecimal claimAmount, List<Long> fileIds) {
            this(expenseTypeId, reason, claimAmount, fileIds, null, null);
        }
    }

    public record ClaimCreated(Long id, String claimNo, String status) {
    }

    public record PageResult<T>(List<T> items, long total, int totalPages, int page, int size) {
    }

    public record ClaimItemView(
            Long id,
            Long expenseTypeId,
            String expenseTypeName,
            BigDecimal amount,
            String description,
            LocalDate occurredDate
    ) {
    }

    public record ClaimSummary(
            Long id,
            String claimNo,
            String status,
            BigDecimal claimAmount,
            String expenseTypeName,
            Instant submittedAt,
            String highestRiskLevel,
            String rejectReason,
            int riskScore,
            String applicantName,
            String departmentName,
            int approvalStage,
            Instant paidAt
    ) {
    }

    public record InvoiceView(
            Long id,
            String contentType,
            String sha256,
            String fileOriginalName,
            String recognizedCode,
            String recognizedNumber,
            LocalDate recognizedDate,
            String recognizedSellerName,
            String recognizedSellerTaxNo,
            String recognizedBuyerName,
            String recognizedBuyerTaxNo,
            BigDecimal recognizedAmount,
            BigDecimal recognizedTax,
            BigDecimal recognizedTotal,
            String confirmedCode,
            String confirmedNumber,
            LocalDate confirmedDate,
            String confirmedSellerName,
            String confirmedSellerTaxNo,
            String confirmedBuyerName,
            String confirmedBuyerTaxNo,
            BigDecimal confirmedAmount,
            BigDecimal confirmedTax,
            BigDecimal confirmedTotal,
            boolean confirmed,
            Integer occupyFlag,
            int tamperRiskScore,
            String tamperNotes
    ) {
    }

    public record HitView(String ruleCode, String level, String message) {
    }

    public record OperationView(String action, String detail, Instant createdAt, String operatorName) {
    }

    public record InvoiceStream(InputStream stream, String contentType, String sha256, String originalName) {
    }

    public record VoucherStream(InputStream stream, String filename) {
    }

    public record ClaimDetail(
            Long id,
            String claimNo,
            String status,
            BigDecimal claimAmount,
            Long expenseTypeId,
            String expenseTypeName,
            String reason,
            Instant submittedAt,
            String highestRiskLevel,
            int riskScore,
            String rejectReason,
            boolean mine,
            String applicantName,
            String departmentName,
            int approvalStage,
            String currentApproverName,
            Instant paidAt,
            String paidByName,
            String paymentRef,
            String budgetMonth,
            String budgetState,
            String semanticSummary,
            boolean voucherReady,
            boolean canApprove,
            boolean canFinanceReview,
            boolean canPay,
            List<ClaimItemView> items,
            List<InvoiceView> invoices,
            List<HitView> hits,
            List<OperationView> operations
    ) {
    }
}

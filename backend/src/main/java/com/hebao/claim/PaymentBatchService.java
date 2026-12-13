package com.hebao.claim;

import com.hebao.admin.Department;
import com.hebao.admin.DepartmentRepository;
import com.hebao.common.BusinessException;
import com.hebao.common.DataMaskingUtil;
import com.hebao.common.HebaoMetrics;
import com.hebao.config.PostCommitExecutor;
import com.hebao.file.ArchiveVoucherService;
import com.hebao.notify.NotificationService;
import com.hebao.user.AppUser;
import com.hebao.user.AppUserRepository;
import com.hebao.user.CurrentUser;
import com.hebao.user.Role;
import jakarta.validation.constraints.NotEmpty;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 财务批量付款批次与银行代发清单服务：按 (departmentId, claimId) 全局有序加锁防死锁，并在事务提交后生成 PDF 归档凭证。
 */
@Service
public class PaymentBatchService {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter BATCH_FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(SHANGHAI);
    private static final DateTimeFormatter CSV_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(SHANGHAI);

    private final PaymentBatchRepository batchRepository;
    private final ExpenseClaimRepository claimRepository;
    private final OperationLogRepository operationLogRepository;
    private final AppUserRepository userRepository;
    private final DepartmentRepository departmentRepository;
    private final ExpenseTypeRepository expenseTypeRepository;
    private final ArchiveVoucherService archiveVoucherService;
    private final NotificationService notificationService;
    private final HebaoMetrics hebaoMetrics;
    private final CurrentUser currentUser;
    private final PostCommitExecutor postCommitExecutor;

    public PaymentBatchService(
            PaymentBatchRepository batchRepository,
            ExpenseClaimRepository claimRepository,
            OperationLogRepository operationLogRepository,
            AppUserRepository userRepository,
            DepartmentRepository departmentRepository,
            ExpenseTypeRepository expenseTypeRepository,
            ArchiveVoucherService archiveVoucherService,
            NotificationService notificationService,
            HebaoMetrics hebaoMetrics,
            CurrentUser currentUser,
            PostCommitExecutor postCommitExecutor
    ) {
        this.batchRepository = batchRepository;
        this.claimRepository = claimRepository;
        this.operationLogRepository = operationLogRepository;
        this.userRepository = userRepository;
        this.departmentRepository = departmentRepository;
        this.expenseTypeRepository = expenseTypeRepository;
        this.archiveVoucherService = archiveVoucherService;
        this.notificationService = notificationService;
        this.hebaoMetrics = hebaoMetrics;
        this.currentUser = currentUser;
        this.postCommitExecutor = postCommitExecutor;
    }

    public List<PaymentBatchView> listBatches() {
        requireFinanceOrAdmin();
        return toBatchViews(batchRepository.findAllByOrderByCreatedAtDesc());
    }

    public ClaimService.PageResult<PaymentBatchView> pageBatches(int page, int size) {
        requireFinanceOrAdmin();
        int safePage = Math.max(0, page);
        int safeSize = Math.min(100, Math.max(1, size));
        Page<PaymentBatch> result = batchRepository.findAllByOrderByCreatedAtDesc(PageRequest.of(safePage, safeSize));
        return new ClaimService.PageResult<>(
                toBatchViews(result.getContent()),
                result.getTotalElements(),
                result.getTotalPages(),
                result.getNumber(),
                result.getSize()
        );
    }

    private List<PaymentBatchView> toBatchViews(List<PaymentBatch> batches) {
        if (batches == null || batches.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<Long> operatorIds = new LinkedHashSet<>();
        List<Long> batchIds = new ArrayList<>(batches.size());
        for (PaymentBatch b : batches) {
            batchIds.add(b.getId());
            if (b.getOperatorId() != null) {
                operatorIds.add(b.getOperatorId());
            }
        }
        Map<Long, String> userNames = new HashMap<>();
        if (!operatorIds.isEmpty()) {
            userRepository.findAllById(operatorIds).forEach(u -> userNames.put(u.getId(), u.getDisplayName()));
        }
        // 单次批量查询归属报销单号，彻底消除 1+N 查询
        Map<Long, List<String>> claimNosByBatch = new HashMap<>();
        for (ExpenseClaim c : claimRepository.findByPaymentBatchIdInOrderByIdAsc(batchIds)) {
            if (c.getPaymentBatchId() != null) {
                claimNosByBatch.computeIfAbsent(c.getPaymentBatchId(), ignored -> new ArrayList<>()).add(c.getClaimNo());
            }
        }
        return batches.stream().map(b -> new PaymentBatchView(
                b.getId(),
                b.getBatchNo(),
                b.getChannel(),
                b.getClaimCount(),
                b.getTotalAmount(),
                b.getStatus(),
                b.getBankRef(),
                b.getRemark(),
                userNames.getOrDefault(b.getOperatorId(), "财务"),
                claimNosByBatch.getOrDefault(b.getId(), List.of()),
                b.getCreatedAt(),
                b.getCompletedAt()
        )).toList();
    }

    private void requireFinanceOrAdmin() {
        AppUser user = currentUser.require();
        if (user.getRole() != Role.FINANCE && user.getRole() != Role.ADMIN) {
            throw new BusinessException(403, "仅财务或管理员可查看付款批次");
        }
    }

    @Transactional
    public PaymentBatchView createAndExecuteBatch(CreateBatchRequest request) {
        AppUser finance = requireFinance();
        LinkedHashSet<Long> dedupIds = new LinkedHashSet<>(request.claimIds());
        if (dedupIds.isEmpty()) {
            throw new BusinessException(400, "请至少勾选 1 笔待打款报销单");
        }
        List<Long> orderedIds = sortByDepartmentAndClaimId(dedupIds);
        List<ExpenseClaim> claims = new ArrayList<>(orderedIds.size());
        BigDecimal total = BigDecimal.ZERO;
        for (Long claimId : orderedIds) {
            ExpenseClaim claim = claimRepository.lockById(claimId)
                    .orElseThrow(() -> new BusinessException(404, "报销单不存在: " + claimId));
            if (!ExpenseClaim.APPROVED.equals(claim.getStatus())) {
                throw new BusinessException(409, "报销单 " + claim.getClaimNo() + " 当前状态非待打款（APPROVED）");
            }
            if (claim.getPaymentBatchId() != null) {
                PaymentBatch existing = batchRepository.findById(claim.getPaymentBatchId()).orElse(null);
                if (existing != null
                        && (PaymentBatch.PENDING.equals(existing.getStatus()) || PaymentBatch.FAILED.equals(existing.getStatus()))) {
                    throw new BusinessException(409,
                            "报销单 " + claim.getClaimNo() + " 已关联待重试批次 " + existing.getBatchNo() + "，请直接重试该批次");
                }
            }
            claims.add(claim);
            total = total.add(claim.getClaimAmount());
        }

        String batchNo = "PAY" + BATCH_FMT.format(Instant.now()) + UUID.randomUUID().toString().substring(0, 4).toUpperCase();
        String bankRef = (request.bankRef() == null || request.bankRef().isBlank())
                ? "BANK-" + batchNo
                : request.bankRef().trim();
        if (bankRef.length() > 64) {
            throw new BusinessException(400, "银行批次流水号长度不能超过 64 个字符");
        }
        PaymentBatch batch = batchRepository.save(PaymentBatch.create(
                batchNo,
                finance.getId(),
                request.channel(),
                claims.size(),
                total,
                bankRef,
                request.remark()
        ));

        for (ExpenseClaim claim : claims) {
            claim.assignPaymentBatch(batch.getId());
        }

        if (Boolean.TRUE.equals(request.simulateFailure())) {
            batch.markFailed("模拟银行渠道回执超时：等待财务复核后点击重试打款");
            batchRepository.save(batch);
            claimRepository.saveAll(claims);
            return toSingleView(batch, finance.getDisplayName(), claims);
        }

        executeClaimsPayout(batch, claims, finance, bankRef);
        return toSingleView(batch, finance.getDisplayName(), claims);
    }

    @Transactional
    public PaymentBatchView retryBatch(Long batchId, String newBankRef) {
        AppUser finance = requireFinance();
        PaymentBatch batch = batchRepository.findById(batchId)
                .orElseThrow(() -> new BusinessException(404, "付款批次不存在"));
        if (!PaymentBatch.FAILED.equals(batch.getStatus()) && !PaymentBatch.PENDING.equals(batch.getStatus())) {
            throw new BusinessException(400, "仅失败或待执行的批次支持重试打款");
        }
        List<ExpenseClaim> linked = claimRepository.findByPaymentBatchIdOrderByIdAsc(batchId);
        LinkedHashSet<Long> linkedIds = new LinkedHashSet<>();
        linked.forEach(c -> linkedIds.add(c.getId()));
        List<Long> orderedIds = sortByDepartmentAndClaimId(linkedIds);

        List<ExpenseClaim> payable = new ArrayList<>();
        for (Long cid : orderedIds) {
            ExpenseClaim locked = claimRepository.lockById(cid).orElseThrow();
            if (ExpenseClaim.APPROVED.equals(locked.getStatus())) {
                payable.add(locked);
            }
        }
        if (payable.isEmpty()) {
            throw new BusinessException(400, "该批次下已无待打款单据");
        }
        String bankRef = (newBankRef != null && !newBankRef.isBlank())
                ? newBankRef.trim()
                : (batch.getBankRef() != null && !batch.getBankRef().isBlank() ? batch.getBankRef() : "RETRY-" + batch.getBatchNo());
        executeClaimsPayout(batch, payable, finance, bankRef);
        return toSingleView(batch, finance.getDisplayName(), payable);
    }

    private List<Long> sortByDepartmentAndClaimId(LinkedHashSet<Long> ids) {
        List<ExpenseClaim> preloaded = claimRepository.findAllById(ids);
        Map<Long, Long> claimUserMap = new HashMap<>();
        preloaded.forEach(c -> claimUserMap.put(c.getId(), c.getUserId()));
        Map<Long, Long> userDeptMap = new HashMap<>();
        userRepository.findAllById(claimUserMap.values().stream().filter(Objects::nonNull).distinct().toList())
                .forEach(u -> userDeptMap.put(u.getId(), u.getDepartmentId()));

        List<Long> sorted = new ArrayList<>(ids);
        sorted.sort(Comparator
                .comparing((Long cid) -> {
                    Long uid = claimUserMap.get(cid);
                    return uid == null ? 0L : userDeptMap.getOrDefault(uid, 0L);
                })
                .thenComparing(Comparator.naturalOrder()));
        return sorted;
    }

    public byte[] exportBatchCsv(Long batchId) {
        AppUser user = currentUser.require();
        if (user.getRole() != Role.FINANCE && user.getRole() != Role.ADMIN) {
            throw new BusinessException(403, "仅财务或管理员可导出银行代发清单");
        }
        PaymentBatch batch = batchRepository.findById(batchId)
                .orElseThrow(() -> new BusinessException(404, "付款批次不存在"));
        List<ExpenseClaim> claims = claimRepository.findByPaymentBatchIdOrderByIdAsc(batchId);

        Map<Long, AppUser> users = new HashMap<>();
        userRepository.findAll().forEach(u -> users.put(u.getId(), u));
        Map<Long, String> depts = new HashMap<>();
        departmentRepository.findAll().forEach(d -> depts.put(d.getId(), d.getName()));
        Map<Long, String> types = new HashMap<>();
        expenseTypeRepository.findAll().forEach(t -> types.put(t.getId(), t.getName()));

        StringBuilder sb = new StringBuilder("\uFEFF");
        sb.append("批次号,报销单号,收款人,所属部门,费用类型,打款金额(元),打款渠道,银行流水号,单据状态,打款时间\n");
        for (ExpenseClaim c : claims) {
            AppUser owner = users.get(c.getUserId());
            String ownerName = owner == null ? "" : owner.getDisplayName();
            String deptName = owner == null ? "" : depts.getOrDefault(owner.getDepartmentId(), "");
            sb.append(csvCell(batch.getBatchNo())).append(',')
                    .append(csvCell(c.getClaimNo())).append(',')
                    .append(csvCell(ownerName)).append(',')
                    .append(csvCell(deptName)).append(',')
                    .append(csvCell(types.getOrDefault(c.getExpenseTypeId(), ""))).append(',')
                    .append(csvCell(c.getClaimAmount().toPlainString())).append(',')
                    .append(csvCell(batch.getChannel())).append(',')
                    .append(csvCell(c.getPaymentRef() != null ? c.getPaymentRef() : batch.getBankRef())).append(',')
                    .append(csvCell(c.getStatus())).append(',')
                    .append(csvCell(c.getPaidAt() == null ? "" : CSV_TIME.format(c.getPaidAt()))).append('\n');
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private void executeClaimsPayout(PaymentBatch batch, List<ExpenseClaim> claims, AppUser finance, String bankRef) {
        List<Long> paidIds = new ArrayList<>(claims.size());
        for (ExpenseClaim claim : claims) {
            claim.markPaid(finance.getId(), bankRef);
            operationLogRepository.save(OperationLog.of(
                    claim.getId(),
                    finance.getId(),
                    "FINANCE_BATCH_PAY",
                    "批量付款批次 " + batch.getBatchNo() + " · 银行流水：" + bankRef
            ));
            claimRepository.save(claim);
            paidIds.add(claim.getId());
            notificationService.notifyUser(claim.getUserId(), claim.getId(),
                    "报销单 " + claim.getClaimNo() + " 已通过批量打款（" + batch.getBatchNo() + "）完成入账");
            hebaoMetrics.recordStatusTransition(claim.getStatus());
            notificationService.pushClaimUpdated(claim.getUserId(), claim.getId(), claim.getClaimNo(), claim.getStatus(), DataMaskingUtil.maskBankRef(bankRef));
        }
        batch.markCompleted(bankRef, "已完成 " + claims.size() + " 笔批量打款并生成电子归档凭证");
        batchRepository.save(batch);
        if (!claims.isEmpty()) {
            ExpenseClaim first = claims.get(0);
            notificationService.pushClaimUpdatedToFinance(first.getId(), batch.getBatchNo(), ExpenseClaim.PAID, "批量付款批次已完成");
        }

        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    for (Long claimId : paidIds) {
                        postCommitExecutor.submit("voucher-archive-" + claimId,
                                () -> archiveVoucherService.archiveAfterCommitQuietly(claimId));
                    }
                }
            });
        } else {
            for (Long claimId : paidIds) {
                postCommitExecutor.submit("voucher-archive-" + claimId,
                        () -> archiveVoucherService.archiveAfterCommitQuietly(claimId));
            }
        }
    }

    private PaymentBatchView toSingleView(PaymentBatch batch, String operatorName, List<ExpenseClaim> claims) {
        return new PaymentBatchView(
                batch.getId(),
                batch.getBatchNo(),
                batch.getChannel(),
                batch.getClaimCount(),
                batch.getTotalAmount(),
                batch.getStatus(),
                batch.getBankRef(),
                batch.getRemark(),
                operatorName,
                claims.stream().map(ExpenseClaim::getClaimNo).toList(),
                batch.getCreatedAt(),
                batch.getCompletedAt()
        );
    }

    private AppUser requireFinance() {
        AppUser user = currentUser.require();
        if (user.getRole() != Role.FINANCE) {
            throw new BusinessException(403, "仅财务人员可执行批量付款操作");
        }
        return user;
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

    public record CreateBatchRequest(
            @NotEmpty List<Long> claimIds,
            String channel,
            String bankRef,
            String remark,
            Boolean simulateFailure
    ) {
    }

    public record RetryBatchRequest(String bankRef) {
    }

    public record PaymentBatchView(
            Long id,
            String batchNo,
            String channel,
            int claimCount,
            BigDecimal totalAmount,
            String status,
            String bankRef,
            String remark,
            String operatorName,
            List<String> claimNos,
            Instant createdAt,
            Instant completedAt
    ) {
    }
}

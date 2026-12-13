package com.hebao.admin;

import com.hebao.claim.ClaimItem;
import com.hebao.claim.ClaimItemRepository;
import com.hebao.claim.ExpenseClaim;
import com.hebao.claim.ExpenseClaimRepository;
import com.hebao.claim.InvoiceRecord;
import com.hebao.claim.InvoiceRecordRepository;
import com.hebao.claim.OperationLog;
import com.hebao.claim.OperationLogRepository;
import com.hebao.claim.RiskHitRecord;
import com.hebao.claim.RiskHitRepository;
import com.hebao.common.TraceIdFilter;
import com.hebao.config.MinioProperties;
import com.hebao.recognition.InvoiceExtraction;
import com.hebao.recognition.InvoiceRecognitionDocument;
import com.hebao.recognition.InvoiceRecognitionRepository;
import com.hebao.risk.RiskAuditSnapshotDocument;
import com.hebao.risk.RiskAuditSnapshotRepository;
import com.hebao.risk.RiskLevel;
import com.hebao.user.AppUser;
import com.hebao.user.AppUserRepository;
import com.hebao.user.Role;
import io.minio.BucketExistsArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.StatObjectArgs;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * 一键企业级仿真数据扩充与自愈服务：幂等创建部门、员工、预算、18 笔全状态全规则演示单据，
 * 并通过 Graphics2D 动态绘制逼真数电票 PNG 样张写入 MinIO、同步补齐 MongoDB 识票与风控审计快照。
 */
@Service
public class DemoDataSeederService {

    private static final Logger log = LoggerFactory.getLogger(DemoDataSeederService.class);
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    private final DepartmentRepository departmentRepository;
    private final DepartmentBudgetRepository budgetRepository;
    private final AppUserRepository appUserRepository;
    private final ExpenseClaimRepository claimRepository;
    private final ClaimItemRepository claimItemRepository;
    private final InvoiceRecordRepository invoiceRepository;
    private final RiskHitRepository riskHitRepository;
    private final OperationLogRepository operationLogRepository;
    private final InvoiceRecognitionRepository recognitionRepository;
    private final RiskAuditSnapshotRepository snapshotRepository;
    private final MinioClient minioClient;
    private final MinioProperties minioProperties;
    private final PasswordEncoder passwordEncoder;

    public DemoDataSeederService(
            DepartmentRepository departmentRepository,
            DepartmentBudgetRepository budgetRepository,
            AppUserRepository appUserRepository,
            ExpenseClaimRepository claimRepository,
            ClaimItemRepository claimItemRepository,
            InvoiceRecordRepository invoiceRepository,
            RiskHitRepository riskHitRepository,
            OperationLogRepository operationLogRepository,
            InvoiceRecognitionRepository recognitionRepository,
            RiskAuditSnapshotRepository snapshotRepository,
            MinioClient minioClient,
            MinioProperties minioProperties,
            PasswordEncoder passwordEncoder
    ) {
        this.departmentRepository = departmentRepository;
        this.budgetRepository = budgetRepository;
        this.appUserRepository = appUserRepository;
        this.claimRepository = claimRepository;
        this.claimItemRepository = claimItemRepository;
        this.invoiceRepository = invoiceRepository;
        this.riskHitRepository = riskHitRepository;
        this.operationLogRepository = operationLogRepository;
        this.recognitionRepository = recognitionRepository;
        this.snapshotRepository = snapshotRepository;
        this.minioClient = minioClient;
        this.minioProperties = minioProperties;
        this.passwordEncoder = passwordEncoder;
    }

    /**
     * 启动时自动检查已存在的 BXDEMO001~018 演示单据，幂等补齐缺失的 MinIO 发票原件 PNG 与 MongoDB 识票报文。
     */
    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void repairExistingDemoAssetsOnStartup() {
        try {
            int repaired = 0;
            for (int i = 1; i <= 18; i++) {
                String claimNo = String.format("BXDEMO%03d", i);
                ExpenseClaim existing = claimRepository.findByClaimNo(claimNo).orElse(null);
                if (existing != null && repairDemoClaimAssets(existing)) {
                    repaired++;
                }
            }
            if (repaired > 0) {
                log.info("已自动自愈补齐 {} 笔内置演示单据的 MinIO 原件影像与 MongoDB 审计报文", repaired);
            }
        } catch (Exception exception) {
            log.warn("启动检查内置演示单据原件自愈跳过: {}", exception.getMessage());
        }
    }

    @Transactional
    public SeedResult seedAll() {
        int createdDepts = 0;
        int createdUsers = 0;
        int createdClaims = 0;

        String currentMonth = YearMonth.now(SHANGHAI).toString();

        var mkt = ensureDepartment("市场部", new BigDecimal("45000.00"), currentMonth);
        if (mkt.created()) createdDepts++;
        var sales = ensureDepartment("销售部", new BigDecimal("60000.00"), currentMonth);
        if (sales.created()) createdDepts++;
        var hr = ensureDepartment("人事行政部", new BigDecimal("25000.00"), currentMonth);
        if (hr.created()) createdDepts++;

        AppUser director = appUserRepository.findByUsername("director").orElseThrow();
        AppUser manager = appUserRepository.findByUsername("manager").orElseThrow();
        AppUser finance = appUserRepository.findByUsername("finance").orElseThrow();
        AppUser employee = appUserRepository.findByUsername("employee").orElseThrow();

        String pwdHash = passwordEncoder.encode("Test123456");

        var salesMgr = ensureUser("sales_mgr", "张总监·销售", Role.MANAGER, sales.dept().getId(), director.getId(), pwdHash);
        if (salesMgr.created()) createdUsers++;
        var mktMgr = ensureUser("mkt_mgr", "李主管·市场", Role.MANAGER, mkt.dept().getId(), director.getId(), pwdHash);
        if (mktMgr.created()) createdUsers++;
        var alice = ensureUser("alice", "陈思远", Role.EMPLOYEE, mkt.dept().getId(), mktMgr.user().getId(), pwdHash);
        if (alice.created()) createdUsers++;
        var bob = ensureUser("bob", "王俊杰", Role.EMPLOYEE, sales.dept().getId(), salesMgr.user().getId(), pwdHash);
        if (bob.created()) createdUsers++;
        var carol = ensureUser("carol", "林微", Role.EMPLOYEE, hr.dept().getId(), director.getId(), pwdHash);
        if (carol.created()) createdUsers++;

        List<DemoSpec> specs = List.of(
                new DemoSpec("BXDEMO001", employee, manager, finance, 1L, "上海客户现场技术支持往返高铁交通费", new BigDecimal("360.00"), 22, "PAID", null, 0, null, null, null, "语义合规校验通过：交通费用与事由一致", "CCB-20261201-001"),
                new DemoSpec("BXDEMO002", alice.user(), mktMgr.user(), finance, 3L, "杭州云栖大会展台搭建期间团队住宿费", new BigDecimal("720.00"), 20, "PAID", null, 0, null, null, null, "语义合规校验通过：住宿类目一致", "CCB-20261202-002"),
                new DemoSpec("BXDEMO003", bob.user(), salesMgr.user(), finance, 2L, "华东区重点客户午餐商务简餐招待", new BigDecimal("190.00"), 18, "PAID", null, 0, null, null, null, "语义合规校验通过：餐饮招待一致", "CCB-20261203-003"),
                new DemoSpec("BXDEMO004", bob.user(), salesMgr.user(), finance, 3L, "大客户年度签约驻场差旅及办公采购", new BigDecimal("5600.00"), 15, "PAID", "R008", 25, RiskLevel.MANUAL, "大额发票：价税合计达到 5000.00", null, "大额单据经财务核验及总监复核通过", "ICBC-20261204-004"),
                new DemoSpec("BXDEMO005", carol.user(), director, finance, 4L, "新员工入职工牌与日常办公耗材批量采购", new BigDecimal("880.00"), 13, "PAID", null, 0, null, null, null, "语义合规校验通过：办公耗材采购", "CMB-20261205-005"),
                new DemoSpec("BXDEMO006", alice.user(), mktMgr.user(), finance, 1L, "北京行业峰会机场接送与市内专车费", new BigDecimal("420.00"), 11, "APPROVED", null, 0, null, null, null, "语义合规校验通过", null),
                new DemoSpec("BXDEMO007", bob.user(), salesMgr.user(), finance, 3L, "深圳渠道伙伴拜访连续三天差旅住宿", new BigDecimal("780.00"), 9, "APPROVED", null, 0, null, null, null, "语义合规校验通过", null),
                new DemoSpec("BXDEMO008", employee, manager, finance, 2L, "研发中心核心版本发布夜宵加班餐饮", new BigDecimal("185.00"), 7, "PENDING_MANAGER", null, 0, null, null, null, "语义合规校验通过", null),
                new DemoSpec("BXDEMO009", bob.user(), salesMgr.user(), finance, 4L, "华南办事处会议室视频会议终端采购", new BigDecimal("5400.00"), 6, "PENDING_MANAGER_DIR", "R008", 25, RiskLevel.MANUAL, "大额发票：价税合计达到 5000.00", null, "大额单据升级至总监复核", null),
                new DemoSpec("BXDEMO010", alice.user(), mktMgr.user(), finance, 2L, "品牌媒体沟通会工作晚餐略超餐饮标准", new BigDecimal("228.00"), 5, "PENDING_FINANCE", "R004", 25, RiskLevel.MANUAL, "费用超标：价税合计超过限额但未超过 20%", "费用超标：价税合计超过限额但未超过 20%", "语义合规校验通过", null),
                new DemoSpec("BXDEMO011", bob.user(), salesMgr.user(), finance, 1L, "同日连续两次同商户出租车连号发票", new BigDecimal("160.00"), 4, "PENDING_FINANCE", "R005", 25, RiskLevel.MANUAL, "连号发票：同一报销单内存在相邻号码发票", "连号发票：同一报销单内存在相邻号码发票", "语义合规校验通过", null),
                new DemoSpec("BXDEMO012", carol.user(), director, finance, 4L, "行政日常文具采购手撕票缺少开票日期", new BigDecimal("320.00"), 3, "PENDING_FINANCE", "R006", 20, RiskLevel.MANUAL, "字段不完整：购方抬头、价税合计、发票号码或开票日期缺失", "字段不完整：购方抬头、价税合计、发票号码或开票日期缺失", "语义合规校验通过", null),
                new DemoSpec("BXDEMO013", employee, manager, finance, 1L, "跨年历史出差高铁票补报（超过180天）", new BigDecimal("450.00"), 3, "PENDING_FINANCE", "R009", 20, RiskLevel.MANUAL, "发票日期异常：开票日期距今已超过 180 天", "发票日期异常：开票日期距今已超过 180 天", "语义合规校验通过", null),
                new DemoSpec("BXDEMO014", alice.user(), mktMgr.user(), finance, 3L, "酒店水单不含税金额与税额勾稽偏差异常", new BigDecimal("650.00"), 2, "PENDING_FINANCE", "R010", 20, RiskLevel.MANUAL, "价税勾稽异常：不含税金额与税额之和不等于价税合计", "价税勾稽异常：不含税金额与税额之和不等于价税合计", "语义合规校验通过", null),
                new DemoSpec("BXDEMO015", bob.user(), salesMgr.user(), finance, 2L, "客户答谢晚宴采购高档烟酒及购物卡礼盒", new BigDecimal("180.00"), 2, "PENDING_FINANCE", "R011", 45, RiskLevel.MANUAL, "AI 语义合规预警：检测到敏感消费关键词「烟酒」", "AI 语义合规预警：检测到敏感消费关键词「烟酒」", "AI 语义合规预警：检测到敏感消费关键词「烟酒」", null),
                new DemoSpec("BXDEMO016", alice.user(), mktMgr.user(), finance, 2L, "重复提交已报销过的餐饮电子发票文件", new BigDecimal("120.00"), 12, "REJECTED", "R001", 60, RiskLevel.REJECT, "重复报销：该发票已在报销单 BXDEMO003 中使用", "重复报销：该发票已在报销单 BXDEMO003 中使用", null, null),
                new DemoSpec("BXDEMO017", carol.user(), director, finance, 4L, "错开成个人抬头的办公设备采购发票", new BigDecimal("490.00"), 10, "REJECTED", "R002", 50, RiskLevel.REJECT, "抬头不一致：购方不是星澜科技", "抬头不一致：购方不是星澜科技", null, null),
                new DemoSpec("BXDEMO018", employee, manager, finance, 3L, "申报800元但关联发票价税合计仅500元", new BigDecimal("800.00"), 8, "REJECTED", "R003", 50, RiskLevel.REJECT, "缺票：报销金额大于发票价税合计", "缺票：报销金额大于发票价税合计", null, null)
        );

        for (DemoSpec spec : specs) {
            var existingOpt = claimRepository.findByClaimNo(spec.claimNo());
            if (existingOpt.isPresent()) {
                repairDemoClaimAssets(existingOpt.get());
                continue;
            }
            seedSingleClaim(spec, director, currentMonth);
            createdClaims++;
        }

        return new SeedResult(createdDepts, createdUsers, createdClaims);
    }

    private boolean repairDemoClaimAssets(ExpenseClaim claim) {
        boolean changed = false;
        List<InvoiceRecord> invoices = invoiceRepository.findByClaimId(claim.getId());
        for (InvoiceRecord inv : invoices) {
            String targetKey = "demo/" + claim.getClaimNo() + ".png";
            if (!objectExistsInMinio(inv.getFileObjectKey())) {
                byte[] png = renderDemoInvoicePng(
                        claim.getClaimNo(),
                        inv.getRecognizedCode() != null ? inv.getRecognizedCode() : "031002400111",
                        inv.effectiveNumber() != null ? inv.effectiveNumber() : ("2631" + claim.getClaimNo().replace("BXDEMO", "9900")),
                        inv.effectiveDate(),
                        inv.effectiveBuyerName() != null ? inv.effectiveBuyerName() : "星澜科技",
                        inv.effectiveBuyerTaxNo() != null ? inv.effectiveBuyerTaxNo() : "91310000MOCK00001X",
                        inv.effectiveSellerNameValue() != null ? inv.effectiveSellerNameValue() : demoSellerName(claim.getClaimNo(), claim.getExpenseTypeId()),
                        inv.effectiveSellerTaxNo() != null ? inv.effectiveSellerTaxNo() : "91310000MOCK00002X",
                        claim.getReason(),
                        inv.effectiveAmount(),
                        inv.effectiveTax(),
                        inv.effectiveTotal() != null ? inv.effectiveTotal() : claim.getClaimAmount()
                );
                uploadDemoBytesToMinio(targetKey, png, "image/png");
                inv.updateFileReference(targetKey, "image/png", claim.getClaimNo() + "-invoice.png");
                invoiceRepository.save(inv);
                changed = true;
            }
            if (recognitionRepository.findByClaimIdOrderByCreatedAtDesc(claim.getId()).isEmpty()) {
                String rawJson = "{\"source\":\"demo-seed\",\"claimNo\":\"" + claim.getClaimNo()
                        + "\",\"invoiceNumber\":\"" + (inv.effectiveNumber() == null ? "" : inv.effectiveNumber())
                        + "\",\"sellerName\":\"" + (inv.effectiveSellerNameValue() == null ? "" : inv.effectiveSellerNameValue())
                        + "\",\"total\":" + (inv.effectiveTotal() == null ? "0.00" : inv.effectiveTotal().toPlainString()) + "}";
                InvoiceExtraction ext = new InvoiceExtraction(
                        inv.getRecognizedCode(),
                        inv.getRecognizedNumber(),
                        inv.getRecognizedDate(),
                        inv.getRecognizedSellerName(),
                        inv.getRecognizedSellerTaxNo(),
                        inv.getRecognizedBuyerName(),
                        inv.getRecognizedBuyerTaxNo(),
                        inv.getRecognizedAmount(),
                        inv.getRecognizedTax(),
                        inv.getRecognizedTotal(),
                        rawJson,
                        inv.getTamperRiskScore(),
                        inv.getTamperNotes()
                );
                recognitionRepository.save(InvoiceRecognitionDocument.create(
                        inv.getId(),
                        claim.getId(),
                        "deepseek-flash",
                        "demo-seed",
                        MDC.get(TraceIdFilter.MDC_KEY),
                        38L,
                        ext
                ));
                changed = true;
            }
        }
        if (snapshotRepository.findByClaimIdOrderByCreatedAtDesc(claim.getId()).isEmpty() && !invoices.isEmpty()) {
            InvoiceRecord inv = invoices.get(0);
            List<RiskAuditSnapshotDocument.HitSnapshot> hitSnaps = riskHitRepository.findByClaimId(claim.getId()).stream()
                    .map(h -> new RiskAuditSnapshotDocument.HitSnapshot(h.getRuleCode(), h.getLevel().name(), h.getMessage(), inv.getId()))
                    .toList();
            snapshotRepository.save(RiskAuditSnapshotDocument.create(
                    claim.getId(),
                    claim.getClaimNo(),
                    "DEMO_SEED",
                    MDC.get(TraceIdFilter.MDC_KEY),
                    12L,
                    claim.getHighestRiskLevel() == null ? "PASS" : claim.getHighestRiskLevel(),
                    claim.getRiskScore(),
                    Map.of("buyerName", "星澜科技", "buyerTaxNo", "91310000MOCK00001X", "source", "demo-seeder"),
                    List.of(new RiskAuditSnapshotDocument.InvoiceFactSnapshot(
                            inv.getId(), inv.getNormalizedNo(), inv.effectiveNumber(), inv.effectiveDate(),
                            inv.effectiveSellerTaxNo(), inv.effectiveBuyerName(), inv.effectiveBuyerTaxNo(),
                            inv.effectiveAmount(), inv.effectiveTax(), inv.effectiveTotal()
                    )),
                    hitSnaps,
                    Map.of("R001", 1L, "R002", 1L, "R011", 5L)
            ));
            changed = true;
        }
        return changed;
    }

    private void seedSingleClaim(DemoSpec spec, AppUser director, String currentMonth) {
        Instant submittedAt = Instant.now().minus(spec.daysAgo(), ChronoUnit.DAYS);
        ExpenseClaim claim = ExpenseClaim.create(
                spec.claimNo(),
                spec.owner().getId(),
                spec.expenseTypeId(),
                spec.reason(),
                spec.amount()
        );
        claim = claimRepository.save(claim);

        String invoiceNo = "2631" + spec.claimNo().replace("BXDEMO", "9900");
        LocalDate invDate = "R009".equals(spec.ruleCode())
                ? LocalDate.now(SHANGHAI).minusDays(210)
                : LocalDate.now(SHANGHAI).minusDays(spec.daysAgo() + 1L);
        String buyerName = "R002".equals(spec.ruleCode()) ? "个人" : "星澜科技";
        BigDecimal invTotal = "R003".equals(spec.ruleCode()) ? new BigDecimal("500.00") : spec.amount();
        BigDecimal invTax = invTotal.multiply(new BigDecimal("0.06")).setScale(2, java.math.RoundingMode.HALF_UP);
        BigDecimal invAmount = "R010".equals(spec.ruleCode())
                ? invTotal.subtract(invTax).subtract(new BigDecimal("5.00"))
                : invTotal.subtract(invTax);

        String sellerName = demoSellerName(spec.claimNo(), spec.expenseTypeId());
        String sellerTaxNo = "91310000MOCK" + String.format("%05d", Math.abs(sellerName.hashCode()) % 100000);
        String buyerTaxNo = "R002".equals(spec.ruleCode()) ? null : "91310000MOCK00001X";
        String objectKey = "demo/" + spec.claimNo() + ".png";
        byte[] pngBytes = renderDemoInvoicePng(
                spec.claimNo(),
                "031002400111",
                "R006".equals(spec.ruleCode()) ? "—" : invoiceNo,
                "R006".equals(spec.ruleCode()) ? null : invDate,
                buyerName,
                buyerTaxNo == null ? "—" : buyerTaxNo,
                sellerName,
                sellerTaxNo,
                spec.reason(),
                invAmount,
                invTax,
                invTotal
        );
        uploadDemoBytesToMinio(objectKey, pngBytes, "image/png");
        String fileHash = sha256Bytes(pngBytes, spec.claimNo());

        InvoiceRecord inv = InvoiceRecord.fromFile(
                claim.getId(),
                objectKey,
                fileHash,
                "image/png",
                spec.claimNo() + "-invoice.png"
        );
        inv.applyRecognition(new InvoiceRecord.RecognitionFields(
                "031002400111",
                "R006".equals(spec.ruleCode()) ? null : invoiceNo,
                "R006".equals(spec.ruleCode()) ? null : invDate,
                sellerName,
                sellerTaxNo,
                buyerName,
                buyerTaxNo,
                invAmount,
                invTax,
                invTotal
        ), "R006".equals(spec.ruleCode()) ? "hash:" + fileHash : "031002400111#" + invoiceNo);
        if ("BXDEMO016".equals(spec.claimNo())) {
            inv.applyTamper(68, "票面金额区域疑似存在翻拍反光与局部字体清晰度不一致，建议复核原件");
        }

        claimItemRepository.save(ClaimItem.create(
                claim.getId(),
                spec.expenseTypeId(),
                spec.amount(),
                spec.reason(),
                LocalDate.now(SHANGHAI).minusDays(spec.daysAgo())
        ));
        operationLogRepository.save(OperationLog.submit(claim.getId(), spec.owner().getId()));

        if (spec.ruleCode() != null) {
            riskHitRepository.save(RiskHitRecord.create(
                    claim.getId(), null, spec.ruleCode(), spec.riskLevel(), spec.hitMessage()
            ));
            claim.updateRiskSummary(spec.riskScore(), spec.riskLevel().name());
        }
        if (spec.semanticSummary() != null) {
            claim.updateSemanticSummary(spec.semanticSummary());
        }

        DepartmentBudget budget = budgetRepository
                .lockByDepartmentIdAndBudgetMonth(spec.owner().getDepartmentId(), currentMonth)
                .orElse(null);

        switch (spec.targetStatus()) {
            case "REJECTED" -> {
                inv.clearOccupy();
                claim.moveTo(ExpenseClaim.REJECTED, spec.rejectReason());
                claim.updateBudgetState(currentMonth, ExpenseClaim.BUDGET_RELEASED);
                operationLogRepository.save(OperationLog.of(claim.getId(), null, "AUTO_REJECT", spec.rejectReason()));
            }
            case "PENDING_FINANCE" -> {
                inv.markOccupied();
                if (budget != null) {
                    budget.freeze(spec.amount());
                    budgetRepository.save(budget);
                }
                claim.moveTo(ExpenseClaim.PENDING_FINANCE, spec.rejectReason());
                claim.updateBudgetState(currentMonth, ExpenseClaim.BUDGET_FROZEN);
                operationLogRepository.save(OperationLog.of(claim.getId(), null, "TO_FINANCE", spec.rejectReason()));
            }
            case "PENDING_MANAGER" -> {
                inv.copyRecognizedToConfirmed();
                inv.markOccupied();
                if (budget != null) {
                    budget.freeze(spec.amount());
                    budgetRepository.save(budget);
                }
                claim.moveTo(ExpenseClaim.PENDING_MANAGER, null);
                claim.assignApprover(spec.manager().getId(), 1);
                claim.updateBudgetState(currentMonth, ExpenseClaim.BUDGET_FROZEN);
                operationLogRepository.save(OperationLog.of(claim.getId(), null, "RECOGNIZED", null));
            }
            case "PENDING_MANAGER_DIR" -> {
                inv.confirmFields(buyerName, invoiceNo, invTotal, spec.finance().getId());
                if (budget != null) {
                    budget.freeze(spec.amount());
                    budgetRepository.save(budget);
                }
                claim.moveTo(ExpenseClaim.PENDING_FINANCE, spec.hitMessage());
                claim.moveTo(ExpenseClaim.PENDING_MANAGER, null);
                claim.assignApprover(director.getId(), 2);
                claim.updateBudgetState(currentMonth, ExpenseClaim.BUDGET_FROZEN);
                operationLogRepository.save(OperationLog.of(claim.getId(), spec.finance().getId(), "FINANCE_CONFIRM", null));
                operationLogRepository.save(OperationLog.of(claim.getId(), spec.manager().getId(), "MANAGER_APPROVE_ESCALATE", spec.rejectReason()));
            }
            case "APPROVED" -> {
                inv.copyRecognizedToConfirmed();
                inv.markOccupied();
                if (budget != null) {
                    budget.freeze(spec.amount());
                    budget.consumeFromFrozen(spec.amount());
                    budgetRepository.save(budget);
                }
                claim.moveTo(ExpenseClaim.PENDING_MANAGER, null);
                claim.moveTo(ExpenseClaim.APPROVED, null);
                claim.assignApprover(null, 3);
                claim.updateBudgetState(currentMonth, ExpenseClaim.BUDGET_CONSUMED);
                operationLogRepository.save(OperationLog.of(claim.getId(), null, "RECOGNIZED", null));
                operationLogRepository.save(OperationLog.of(claim.getId(), spec.manager().getId(), "MANAGER_APPROVE", null));
            }
            case "PAID" -> {
                inv.copyRecognizedToConfirmed();
                inv.markOccupied();
                if (budget != null) {
                    budget.freeze(spec.amount());
                    budget.consumeFromFrozen(spec.amount());
                    budgetRepository.save(budget);
                }
                claim.moveTo(ExpenseClaim.PENDING_MANAGER, null);
                claim.moveTo(ExpenseClaim.APPROVED, null);
                claim.assignApprover(null, 3);
                claim.markPaid(spec.finance().getId(), spec.paymentRef());
                claim.updateBudgetState(currentMonth, ExpenseClaim.BUDGET_CONSUMED);
                operationLogRepository.save(OperationLog.of(claim.getId(), null, "RECOGNIZED", null));
                operationLogRepository.save(OperationLog.of(claim.getId(), spec.manager().getId(), "MANAGER_APPROVE", null));
                operationLogRepository.save(OperationLog.of(claim.getId(), spec.finance().getId(), "FINANCE_PAY", "打款凭证：" + spec.paymentRef()));
            }
            default -> {
            }
        }

        claim.backdateForDemo(submittedAt, "PAID".equals(spec.targetStatus()) ? submittedAt.plus(1, ChronoUnit.DAYS) : null);
        inv = invoiceRepository.save(inv);
        claimRepository.save(claim);

        String rawJson = "{\"source\":\"demo-seed\",\"claimNo\":\"" + spec.claimNo()
                + "\",\"invoiceNumber\":\"" + ("R006".equals(spec.ruleCode()) ? "" : invoiceNo)
                + "\",\"sellerName\":\"" + sellerName
                + "\",\"total\":" + invTotal.toPlainString() + "}";
        recognitionRepository.save(InvoiceRecognitionDocument.create(
                inv.getId(),
                claim.getId(),
                "deepseek-flash",
                "demo-seed",
                MDC.get(TraceIdFilter.MDC_KEY),
                38L,
                new InvoiceExtraction(
                        "031002400111",
                        "R006".equals(spec.ruleCode()) ? null : invoiceNo,
                        "R006".equals(spec.ruleCode()) ? null : invDate,
                        sellerName,
                        sellerTaxNo,
                        buyerName,
                        buyerTaxNo,
                        invAmount,
                        invTax,
                        invTotal,
                        rawJson,
                        inv.getTamperRiskScore(),
                        inv.getTamperNotes()
                )
        ));

        List<RiskAuditSnapshotDocument.HitSnapshot> hitSnaps = spec.ruleCode() == null
                ? List.of()
                : List.of(new RiskAuditSnapshotDocument.HitSnapshot(spec.ruleCode(), spec.riskLevel().name(), spec.hitMessage(), inv.getId()));
        snapshotRepository.save(RiskAuditSnapshotDocument.create(
                claim.getId(),
                claim.getClaimNo(),
                "DEMO_SEED",
                MDC.get(TraceIdFilter.MDC_KEY),
                12L,
                spec.riskLevel() == null ? "PASS" : spec.riskLevel().name(),
                spec.riskScore(),
                Map.of("buyerName", "星澜科技", "buyerTaxNo", "91310000MOCK00001X", "source", "demo-seeder"),
                List.of(new RiskAuditSnapshotDocument.InvoiceFactSnapshot(
                        inv.getId(), inv.getNormalizedNo(), invoiceNo, invDate,
                        sellerTaxNo, buyerName, buyerTaxNo,
                        invAmount, invTax, invTotal
                )),
                hitSnaps,
                Map.of("R001", 1L, "R002", 1L, "R011", 5L)
        ));
    }

    private boolean objectExistsInMinio(String objectKey) {
        if (objectKey == null || objectKey.isBlank()) {
            return false;
        }
        try {
            minioClient.statObject(StatObjectArgs.builder()
                    .bucket(minioProperties.bucket())
                    .object(objectKey)
                    .build());
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private void uploadDemoBytesToMinio(String objectKey, byte[] bytes, String contentType) {
        try {
            boolean exists = minioClient.bucketExists(BucketExistsArgs.builder().bucket(minioProperties.bucket()).build());
            if (!exists) {
                minioClient.makeBucket(MakeBucketArgs.builder().bucket(minioProperties.bucket()).build());
            }
            minioClient.putObject(PutObjectArgs.builder()
                    .bucket(minioProperties.bucket())
                    .object(objectKey)
                    .stream(new ByteArrayInputStream(bytes), bytes.length, -1)
                    .contentType(contentType)
                    .build());
        } catch (Exception exception) {
            log.warn("上传演示发票影像至 MinIO 失败 key={}: {}", objectKey, exception.getMessage());
        }
    }

    /**
     * 使用 Java Graphics2D 动态绘制高仿真中国电子发票（数电票）PNG 影像样张。
     */
    public static byte[] renderDemoInvoicePng(
            String claimNo,
            String invoiceCode,
            String invoiceNo,
            LocalDate invoiceDate,
            String buyerName,
            String buyerTaxNo,
            String sellerName,
            String sellerTaxNo,
            String itemDesc,
            BigDecimal amount,
            BigDecimal tax,
            BigDecimal total
    ) {
        int width = 860;
        int height = 500;
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            Color paper = new Color(255, 253, 248);
            Color redLine = new Color(185, 43, 39);
            Color ink = new Color(30, 41, 59);
            Color sealColor = new Color(210, 45, 45, 165);

            g.setColor(paper);
            g.fillRect(0, 0, width, height);

            Font titleFont = new Font(Font.SANS_SERIF, Font.BOLD, 24);
            Font labelFont = new Font(Font.SANS_SERIF, Font.PLAIN, 13);
            Font valueFont = new Font(Font.SANS_SERIF, Font.BOLD, 13);
            Font monoFont = new Font(Font.MONOSPACED, Font.BOLD, 14);

            g.setColor(redLine);
            g.setFont(titleFont);
            g.drawString("电子发票（普通发票）", 300, 48);
            g.setStroke(new BasicStroke(2f));
            g.drawLine(275, 58, 565, 58);
            g.setStroke(new BasicStroke(1f));
            g.drawLine(275, 63, 565, 63);

            // 发票监制椭圆章
            g.setColor(sealColor);
            g.setStroke(new BasicStroke(2f));
            g.drawOval(355, 16, 130, 56);
            g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 11));
            g.drawString("全国统一发票监制章", 368, 48);

            // 右上角票号与日期
            g.setColor(ink);
            g.setFont(labelFont);
            g.drawString("发票代码：" + (invoiceCode == null ? "031002400111" : invoiceCode), 605, 34);
            g.drawString("发票号码：" + (invoiceNo == null ? "—" : invoiceNo), 605, 54);
            g.drawString("开票日期：" + (invoiceDate == null ? "缺失" : invoiceDate.toString()), 605, 74);

            // 主体双栏边框
            g.setColor(redLine);
            g.setStroke(new BasicStroke(1.5f));
            g.drawRect(36, 90, 788, 340);
            g.drawLine(36, 195, 824, 195);
            g.drawLine(36, 335, 824, 335);
            g.drawLine(36, 385, 824, 385);
            g.drawLine(430, 90, 430, 195);

            // 购买方（左栏）与销售方（右栏）
            g.setFont(valueFont);
            g.drawString("购 买 方 信 息", 48, 114);
            g.drawString("销 售 方 信 息", 442, 114);

            g.setColor(ink);
            g.setFont(labelFont);
            g.drawString("名        称：" + (buyerName == null ? "" : buyerName), 48, 145);
            g.drawString("纳税人识别号：" + (buyerTaxNo == null ? "—" : buyerTaxNo), 48, 173);

            g.drawString("名        称：" + (sellerName == null ? "" : sellerName), 442, 145);
            g.drawString("纳税人识别号：" + (sellerTaxNo == null ? "—" : sellerTaxNo), 442, 173);

            // 明细区
            g.setColor(redLine);
            g.drawString("项目名称 / 费用摘要", 52, 220);
            g.drawString("不含税金额 (¥)", 470, 220);
            g.drawString("税率", 615, 220);
            g.drawString("税额 (¥)", 705, 220);

            g.setColor(ink);
            g.setFont(valueFont);
            String desc = itemDesc == null ? "企业公务费用" : (itemDesc.length() > 26 ? itemDesc.substring(0, 26) + "..." : itemDesc);
            g.drawString("*现代服务* " + desc, 52, 258);
            g.setFont(monoFont);
            g.drawString(amount == null ? "0.00" : amount.toPlainString(), 475, 258);
            g.drawString("6%", 618, 258);
            g.drawString(tax == null ? "0.00" : tax.toPlainString(), 708, 258);

            g.setFont(labelFont);
            g.setColor(redLine);
            g.drawString("合        计", 52, 318);
            g.setColor(ink);
            g.setFont(monoFont);
            g.drawString("¥ " + (amount == null ? "0.00" : amount.toPlainString()), 470, 318);
            g.drawString("¥ " + (tax == null ? "0.00" : tax.toPlainString()), 705, 318);

            // 价税合计行
            g.setColor(redLine);
            g.setFont(valueFont);
            g.drawString("价税合计（小写）", 52, 366);
            g.setColor(new Color(185, 28, 28));
            g.setFont(new Font(Font.MONOSPACED, Font.BOLD, 18));
            g.drawString("¥ " + (total == null ? "0.00" : total.toPlainString()), 470, 367);

            // 备注栏
            g.setColor(ink);
            g.setFont(labelFont);
            g.drawString("备 注：关联演示报销单号 " + claimNo + " · Hebao 智能费控平台归档电子票样", 52, 413);

            // 销方财务专用章
            g.setColor(sealColor);
            g.setStroke(new BasicStroke(2f));
            g.drawOval(640, 378, 150, 74);
            g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 12));
            String shortSeller = sellerName != null && sellerName.length() > 10 ? sellerName.substring(0, 10) : (sellerName == null ? "示例商户" : sellerName);
            g.drawString(shortSeller, 658, 412);
            g.drawString("发票专用章", 682, 434);

            g.setColor(new Color(100, 116, 139));
            g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
            g.drawString("开票人：系统电子开票    复核：财务专员    收款人：电子结算中心", 38, 462);
        } finally {
            g.dispose();
        }
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            ImageIO.write(img, "png", out);
            return out.toByteArray();
        } catch (Exception exception) {
            throw new IllegalStateException("渲染演示发票图片失败", exception);
        }
    }

    private DeptResult ensureDepartment(String name, BigDecimal monthlyLimit, String month) {
        var existing = departmentRepository.findByName(name);
        if (existing.isPresent()) {
            Department dept = existing.get();
            if (budgetRepository.findByDepartmentIdAndBudgetMonth(dept.getId(), month).isEmpty()) {
                budgetRepository.save(DepartmentBudget.create(dept.getId(), month, monthlyLimit));
            }
            return new DeptResult(dept, false);
        }
        Department saved = departmentRepository.save(Department.create(name));
        budgetRepository.save(DepartmentBudget.create(saved.getId(), month, monthlyLimit));
        return new DeptResult(saved, true);
    }

    private UserResult ensureUser(
            String username,
            String displayName,
            Role role,
            Long deptId,
            Long managerId,
            String pwdHash
    ) {
        var existing = appUserRepository.findByUsername(username);
        if (existing.isPresent()) {
            return new UserResult(existing.get(), false);
        }
        AppUser saved = appUserRepository.save(AppUser.create(username, pwdHash, displayName, role, deptId, managerId));
        return new UserResult(saved, true);
    }

    private static String demoSellerName(String claimNo, Long expenseTypeId) {
        if ("BXDEMO002".equals(claimNo) || "BXDEMO006".equals(claimNo) || "BXDEMO012".equals(claimNo) || "BXDEMO015".equals(claimNo)) {
            return "沪上臻味商务餐饮有限公司";
        }
        if (expenseTypeId != null && expenseTypeId == 1L) return "中铁快运电子客票服务";
        if (expenseTypeId != null && expenseTypeId == 2L) return "悦享商旅餐饮管理有限公司";
        if (expenseTypeId != null && expenseTypeId == 3L) return "亚朵精选酒店管理集团";
        if (expenseTypeId != null && expenseTypeId == 4L) return "得力企业办公用品旗舰店";
        return "示例生态科技服务有限公司";
    }

    private static String sha256Bytes(byte[] bytes, String fallbackSeed) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            return HexFormat.of().formatHex(digest);
        } catch (Exception exception) {
            return "0".repeat(64);
        }
    }

    private record DeptResult(Department dept, boolean created) {
    }

    private record UserResult(AppUser user, boolean created) {
    }

    private record DemoSpec(
            String claimNo,
            AppUser owner,
            AppUser manager,
            AppUser finance,
            Long expenseTypeId,
            String reason,
            BigDecimal amount,
            int daysAgo,
            String targetStatus,
            String ruleCode,
            int riskScore,
            RiskLevel riskLevel,
            String hitMessage,
            String rejectReason,
            String semanticSummary,
            String paymentRef
    ) {
    }

    public record SeedResult(int createdDepartments, int createdUsers, int createdClaims) {
    }
}

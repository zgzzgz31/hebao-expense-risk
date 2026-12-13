package com.hebao;

import com.hebao.admin.ApprovalFlowRule;
import com.hebao.admin.ApprovalFlowRuleRepository;
import com.hebao.admin.ApprovalFlowService;
import com.hebao.admin.DashboardService;
import com.hebao.admin.DepartmentBudgetService;
import com.hebao.claim.ClaimItem;
import com.hebao.claim.ClaimItemRepository;
import com.hebao.claim.ClaimMessage;
import com.hebao.claim.ClaimNumberService;
import com.hebao.claim.ExpenseClaim;
import com.hebao.claim.ExpenseClaimRepository;
import com.hebao.claim.InvoiceRecord;
import com.hebao.claim.InvoiceRecordRepository;
import com.hebao.claim.OperationLog;
import com.hebao.claim.OperationLogRepository;
import com.hebao.common.BusinessException;
import com.hebao.common.DataMaskingUtil;
import com.hebao.common.HebaoMetrics;
import com.hebao.config.RabbitConfig;
import com.hebao.file.ArchiveVoucherService;
import com.hebao.notify.Notice;
import com.hebao.notify.NotificationRepository;
import com.hebao.notify.SseNotificationHub;
import com.hebao.outbox.OutboxEvent;
import com.hebao.outbox.OutboxEventRepository;
import com.hebao.outbox.OutboxRelayService;
import com.hebao.recognition.PdfDigitalInvoiceParser;
import com.hebao.recognition.RecognitionService;
import com.hebao.risk.DynamicSpelRuleEvaluator;
import com.hebao.risk.RiskContextService;
import com.hebao.risk.RiskEngine;
import com.hebao.risk.RiskLevel;
import com.hebao.user.AppUser;
import com.hebao.user.AppUserRepository;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.apache.pdfbox.pdmodel.interactive.form.PDSignatureField;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.IndexInfo;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureObservability
class EnterpriseV6HardeningIntegrationTest {

    private static final byte[] PNG = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private OutboxRelayService outboxRelayService;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private DynamicSpelRuleEvaluator spelEvaluator;

    @Autowired
    private ArchiveVoucherService archiveVoucherService;

    @Autowired
    private ApprovalFlowRuleRepository approvalFlowRuleRepository;

    @Autowired
    private ApprovalFlowService approvalFlowService;

    @Autowired
    private ExpenseClaimRepository claimRepository;

    @Autowired
    private ClaimItemRepository claimItemRepository;

    @Autowired
    private InvoiceRecordRepository invoiceRepository;

    @Autowired
    private OperationLogRepository operationLogRepository;

    @Autowired
    private RiskContextService riskContextService;

    @Autowired
    private DashboardService dashboardService;

    @Autowired
    private DepartmentBudgetService departmentBudgetService;

    @Autowired
    private AppUserRepository userRepository;

    @Autowired
    private SseNotificationHub sseNotificationHub;

    @Autowired
    private ClaimNumberService claimNumberService;

    @Autowired
    private RecognitionService recognitionService;

    @Autowired
    private NotificationRepository notificationRepository;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private MongoTemplate mongoTemplate;

    @Autowired
    private HebaoMetrics hebaoMetrics;

    @Test
    void concurrentAfterCommitOutboxExceedingPoolSizeDoesNotDeadlockAndManualRetryGuardsSent() throws Exception {
        TransactionTemplate txTemplate = new TransactionTemplate(transactionManager);
        int concurrency = 16; // 超出 HikariCP 默认 10 连接池，验证 afterCommit 异步提交彻底消除连接池自死锁
        List<Long> createdIds = new ArrayList<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<CompletableFuture<Void>> futures = new ArrayList<>();
            for (int i = 0; i < concurrency; i++) {
                final long fakeClaimId = 900_000L + i;
                futures.add(CompletableFuture.runAsync(() -> txTemplate.executeWithoutResult(status ->
                        outboxRelayService.enqueue("TEST_CONC", fakeClaimId, RabbitConfig.EXCHANGE, "recognize",
                                ClaimMessage.of(fakeClaimId, "RECOGNIZE"))), pool));
            }
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).get(10, TimeUnit.SECONDS);
        }

        // 验证 OutboxEvent.resetForManualRetry 拦截 SENT 且对 FAILED 重置 retryCount=0
        OutboxEvent sentEvent = OutboxEvent.pending(
                "evt-sent-" + UUID.randomUUID(), "TEST", 1L, RabbitConfig.EXCHANGE, "recognize", "{}", null);
        sentEvent.markSent();
        BusinessException blocked = assertThrows(BusinessException.class, sentEvent::resetForManualRetry);
        assertEquals(409, blocked.getCode());

        OutboxEvent failedEvent = OutboxEvent.pending(
                "evt-fail-" + UUID.randomUUID(), "TEST", 2L, RabbitConfig.EXCHANGE, "recognize", "{}", null);
        failedEvent.markRetry("err1", 2);
        failedEvent.markRetry("err2", 2);
        assertEquals(OutboxEvent.FAILED, failedEvent.getStatus());
        assertEquals(2, failedEvent.getRetryCount());
        failedEvent.resetForManualRetry();
        assertEquals(OutboxEvent.PENDING, failedEvent.getStatus());
        assertEquals(0, failedEvent.getRetryCount());

        // 验证已投递历史事件归档清理
        OutboxEvent oldSent = OutboxEvent.pending(
                "evt-old-" + UUID.randomUUID(), "TEST", 3L, RabbitConfig.EXCHANGE, "recognize", "{}", null);
        oldSent.markSent();
        ReflectionTestUtils.setField(oldSent, "sentAt", Instant.now().minus(30, ChronoUnit.DAYS));
        oldSent = outboxEventRepository.save(oldSent);
        createdIds.add(oldSent.getId());

        int deleted = outboxRelayService.cleanupSentEventsOlderThan(Duration.ofDays(14));
        assertTrue(deleted >= 1);
        assertFalse(outboxEventRepository.existsById(oldSent.getId()));

        // 验证同部门 12 并发 freezeForClaim（涵盖事务内冷月与事务外冷月，零 InnoDB 死锁且零 OptimisticLockException）
        AppUser emp = userRepository.findByUsername("employee").orElseThrow();
        List<ExpenseClaim> concurrentClaims = new ArrayList<>();
        String coldMonth = "2029-" + String.format("%02d", 1 + (Math.abs(UUID.randomUUID().hashCode()) % 12));
        for (int i = 0; i < 12; i++) {
            ExpenseClaim c = ExpenseClaim.create(
                    "BXCON" + UUID.randomUUID().toString().substring(0, 7).toUpperCase(),
                    emp.getId(), 2L, "同部门高并发预算冻结锁测试", new BigDecimal("10.00")
            );
            c.updateBudgetState(coldMonth, ExpenseClaim.BUDGET_NONE);
            concurrentClaims.add(claimRepository.save(c));
        }
        TransactionTemplate innerTx = new TransactionTemplate(transactionManager);
        java.util.concurrent.CountDownLatch ready = new java.util.concurrent.CountDownLatch(concurrentClaims.size());
        java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<CompletableFuture<Void>> futures = concurrentClaims.stream()
                    .map(c -> CompletableFuture.runAsync(() -> {
                        ready.countDown();
                        try {
                            go.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        innerTx.executeWithoutResult(st -> departmentBudgetService.freezeForClaim(c, emp.getDepartmentId()));
                    }, pool))
                    .toList();
            ready.await(5, TimeUnit.SECONDS);
            go.countDown();
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).get(15, TimeUnit.SECONDS);
        } finally {
            concurrentClaims.forEach(c -> {
                if (ExpenseClaim.BUDGET_FROZEN.equals(c.getBudgetState())) {
                    departmentBudgetService.releaseForClaim(c);
                }
            });
        }
    }

    @Test
    void browserPrometheusReturns200WithAlignedMetricsAnd4xxExceptionsAreNotSwallowedAs500() throws Exception {
        hebaoMetrics.refreshPersistedGauges();
        hebaoMetrics.recordRecognitionDuration("pdf+vlm-verify", 320);

        mockMvc.perform(get("/actuator/prometheus")
                        .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("hebao_claims_persisted")))
                .andExpect(content().string(containsString("hebao_risk_hits_persisted")))
                .andExpect(content().string(containsString("hebao_risk_hits_persisted_by_rule")))
                .andExpect(content().string(containsString("hebao_recognition_duration_seconds_bucket")))
                .andExpect(content().string(containsString("mode=\"pdf+vlm-verify\"")))
                .andExpect(content().string(containsString("mode=\"cache:pdf+vlm-verify\"")));

        // 405 Method Not Allowed
        String empToken = loginToken("employee", "Test123456", "10.20.0.1");
        mockMvc.perform(delete("/api/system/info")
                        .header("Authorization", "Bearer " + empToken))
                .andExpect(status().isMethodNotAllowed());
        // 415 Unsupported Media Type
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("plain"))
                .andExpect(status().isUnsupportedMediaType());
        // 400 Bad Request on invalid query param type
        mockMvc.perform(get("/api/claims/page?page=not_a_number")
                        .header("Authorization", "Bearer " + empToken))
                .andExpect(status().isBadRequest());
        // 406 Not Acceptable
        mockMvc.perform(get("/api/system/info")
                        .header("Accept", "application/xml"))
                .andExpect(status().isNotAcceptable());
    }

    @Test
    void spelAstSandboxBlocksOperatorMatchesAllowsLiteralParenAndDryRunDoesNotCache() {
        spelEvaluator.evictCompiledCache();
        DynamicSpelRuleEvaluator.DynamicRuleFacts facts = new DynamicSpelRuleEvaluator.DynamicRuleFacts(
                new BigDecimal("600.00"), "餐饮", "采购cat(1)测试耗材", 1, new BigDecimal("600.00"), "AT(T)科技", 10
        );

        // 原生无括号 matches 运算符被 AST 拦截防 ReDoS
        assertThrows(BusinessException.class, () -> spelEvaluator.dryRun("#reason matches '(a+)+b'", facts));
        assertThrows(BusinessException.class, () -> spelEvaluator.dryRun("new java.lang.String('abc').length() > 0", facts));
        assertThrows(BusinessException.class, () -> spelEvaluator.dryRun("#root != null", facts));

        // 合法字符串字面量含 t( 不再被字符串扫描误杀
        assertTrue(spelEvaluator.dryRun("#reason.contains('cat(1)')", facts));
        assertTrue(spelEvaluator.dryRun("#sellerNames.contains('AT(T)')", facts));

        // dryRun 绝不写入编译缓存
        Map<?, ?> cache = (Map<?, ?>) ReflectionTestUtils.getField(spelEvaluator, "compiledCache");
        assertNotNull(cache);
        assertEquals(0, cache.size(), "dryRun 不应污染常驻 SpEL 编译缓存");

        // 短银行流水号脱敏无重叠明文泄露
        assertEquals("***", DataMaskingUtil.maskBankRef("123456"));
        assertEquals("PA****34", DataMaskingUtil.maskBankRef("PAY1234"));
        assertEquals("PA****45", DataMaskingUtil.maskBankRef("PAY12345"));
        assertEquals("BANK****9876", DataMaskingUtil.maskBankRef("BANK202612129876"));
    }

    @Test
    void loginLockoutNormalizesUsernameCaseAndIgnoresSpoofedForwardedForFromUntrustedSource() throws Exception {
        // 1. 校验可信代理头处理：公网直连伪造 XFF 必须被忽略
        MockHttpServletRequest untrustedReq = new MockHttpServletRequest();
        untrustedReq.setRemoteAddr("198.51.100.77");
        untrustedReq.addHeader("X-Forwarded-For", "1.2.3.4");
        assertEquals("198.51.100.77", invokeResolveClientIp(untrustedReq));

        MockHttpServletRequest trustedReq = new MockHttpServletRequest();
        trustedReq.setRemoteAddr("127.0.0.1");
        trustedReq.addHeader("X-Forwarded-For", "1.2.3.4, 203.0.113.55");
        assertEquals("203.0.113.55", invokeResolveClientIp(trustedReq));

        // 2. 大小写变体共用同一登录失败锁定桶
        String uname = "case_" + UUID.randomUUID().toString().substring(0, 6);
        String ip = "203.0.113.88";
        for (int i = 0; i < 3; i++) {
            mockMvc.perform(post("/api/auth/login")
                            .header("X-Forwarded-For", ip)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"username\":\"" + uname.toLowerCase() + "\",\"password\":\"bad\"}"))
                    .andExpect(status().isUnauthorized());
        }
        for (int i = 0; i < 2; i++) {
            mockMvc.perform(post("/api/auth/login")
                            .header("X-Forwarded-For", ip)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"username\":\"" + uname.toUpperCase() + "\",\"password\":\"bad\"}"))
                    .andExpect(status().isUnauthorized());
        }
        mockMvc.perform(post("/api/auth/login")
                        .header("X-Forwarded-For", ip)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + uname + "\",\"password\":\"Test123456\"}"))
                .andExpect(status().isTooManyRequests());
    }

    @Test
    void r006LockedAndChecksBuyerTaxNoAndPdfEmptySigDoesNotBypassTamperAndGiantPageScalesDpi() throws Exception {
        String adminToken = loginToken("admin", "Test123456", "10.20.1.1");
        mockMvc.perform(put("/api/settings/rules/R006")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("不能关闭")));

        // 企业配置购方税号时，发票缺少购方税号必须命中 R006
        RiskEngine engine = new RiskEngine();
        RiskEngine.InvoiceFact missingBuyerTax = new RiskEngine.InvoiceFact(
                1L, "#8888", "8888", LocalDate.of(2026, 12, 10),
                "91310000S1", "星澜科技", new BigDecimal("100.00"),
                "sha-r006", null, new BigDecimal("94.34"), new BigDecimal("5.66"), 0, null
        );
        RiskEngine.Outcome r006Outcome = engine.evaluate(new RiskEngine.Context(
                new BigDecimal("100.00"), new BigDecimal("500.00"), "星澜科技",
                new BigDecimal("0.20"), 3, 5, new BigDecimal("5000.00"),
                true, false, false, false, 1,
                List.of(missingBuyerTax), List.of(), "91310000MOCK00001X", 180, false, false
        ));
        assertEquals(RiskLevel.MANUAL, r006Outcome.level());
        assertTrue(r006Outcome.hits().stream().anyMatch(h -> "R006".equals(h.code())));

        // 空 /Sig 字典不能短路跳过篡改规则
        byte[] emptySigPdf = createPdfWithEmptySignatureDict();
        byte[] suffix = "\n% tampered\n%%EOF\n".getBytes(StandardCharsets.ISO_8859_1);
        byte[] combined = new byte[emptySigPdf.length + suffix.length];
        System.arraycopy(emptySigPdf, 0, combined, 0, emptySigPdf.length);
        System.arraycopy(suffix, 0, combined, emptySigPdf.length, suffix.length);
        PdfDigitalInvoiceParser parser = new PdfDigitalInvoiceParser();
        var parsed = parser.tryParse(combined);
        assertTrue(parsed.isPresent());
        assertTrue(parsed.get().tamperRiskScore() >= 55, "空签章字典不可绕过 PDF 防伪检测");

        // 伪造 ByteRange 间隙包含大段未签名内容（即使 signedEnd 覆盖文件尾部）仍必须被防伪拦截
        byte[] forgedGapPdf = createPdfWithForgedUnsignedByteRangeGap();
        try (PDDocument loadedForged = Loader.loadPDF(forgedGapPdf)) {
            Object forgedAssessment = ReflectionTestUtils.invokeMethod(
                    PdfDigitalInvoiceParser.class, "assessPdfIntegrity", loadedForged, forgedGapPdf);
            int forgedScore = (int) ReflectionTestUtils.invokeMethod(forgedAssessment, "score");
            assertTrue(forgedScore >= 80, "ByteRange 中间留出未签名篡改间隙必须检出高危篡改: " + forgedScore);
        }

        // 超大页面尺寸自动下调渲染 DPI 防止 OOM
        PDPage giantPage = new PDPage(new PDRectangle(10_000f, 10_000f));
        float safeDpi = ReflectionTestUtils.invokeMethod(PdfDigitalInvoiceParser.class, "computeSafeRenderDpi", giantPage);
        assertTrue(safeDpi <= 40f, "超大尺寸 PDF 页面应自动缩放渲染 DPI: " + safeDpi);
    }

    @Test
    void voucherWrapsAndPaginatesAndPaidRefreshesApprovedVoucher() throws Exception {
        AppUser emp = userRepository.findByUsername("employee").orElseThrow();
        String finToken = loginToken("finance", "Test123456", "10.20.2.1");

        ExpenseClaim claim = ExpenseClaim.create(
                "BXVCH" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(),
                emp.getId(), 2L,
                "超长报销事由自动折行与多页跨页分页归档测试：" + "客户端现场支持交通餐饮住宿综合费用明细说明".repeat(4),
                new BigDecimal("180.00")
        );
        claim.moveTo(ExpenseClaim.PENDING_MANAGER, null);
        claim.moveTo(ExpenseClaim.APPROVED, null);
        claim = claimRepository.save(claim);

        // 写入 45 条日志确保跨页渲染
        List<OperationLog> manyLogs = new ArrayList<>();
        for (int i = 0; i < 45; i++) {
            manyLogs.add(OperationLog.of(claim.getId(), emp.getId(), "AUDIT_STEP_" + i,
                    "第 " + i + " 条详细流转记录：验证归档凭证长文本按字体宽度折行与自动换页不截断"));
        }
        operationLogRepository.saveAll(manyLogs);

        // 1. APPROVED 阶段先下载生成一次旧凭证（此时无打款流水号）
        byte[] approvedPdf = mockMvc.perform(get("/api/claims/" + claim.getId() + "/voucher")
                        .header("Authorization", "Bearer " + finToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        try (PDDocument doc = Loader.loadPDF(approvedPdf)) {
            assertTrue(doc.getNumberOfPages() >= 2, "超过单页的凭证必须自动跨页而非截断");
            String text = new PDFTextStripper().getText(doc);
            assertTrue(text.contains("AUDIT_STEP_44"), "末尾审批轨迹不得被静默丢弃");
        }

        // 2. 财务打款 PAID -> 旧 APPROVED 凭证缓存键立即失效并刷新出带打款流水的新凭证
        String payRef = "PAY-REFRESH-20261213-888";
        mockMvc.perform(post("/api/finance/claims/" + claim.getId() + "/pay")
                        .header("Authorization", "Bearer " + finToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"paymentRef\":\"" + payRef + "\"}"))
                .andExpect(status().isOk());

        byte[] paidPdf = mockMvc.perform(get("/api/claims/" + claim.getId() + "/voucher")
                        .header("Authorization", "Bearer " + finToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        try (PDDocument doc = Loader.loadPDF(paidPdf)) {
            String text = new PDFTextStripper().getText(doc);
            assertTrue(text.contains(payRef), "打款后的电子归档凭证必须强制刷新包含银行流水号");
        }

        // 3. 无 CJK 字体（降级 Helvetica）场景下多页续页页眉仍能正常生成不抛 IllegalArgumentException
        Object oldFontChecked = ReflectionTestUtils.getField(ArchiveVoucherService.class, "fontChecked");
        Object oldTtf = ReflectionTestUtils.getField(ArchiveVoucherService.class, "cachedTtfBytes");
        Object oldTtc = ReflectionTestUtils.getField(ArchiveVoucherService.class, "cachedTtcFile");
        try {
            ReflectionTestUtils.setField(ArchiveVoucherService.class, "fontChecked", true);
            ReflectionTestUtils.setField(ArchiveVoucherService.class, "cachedTtfBytes", null);
            ReflectionTestUtils.setField(ArchiveVoucherService.class, "cachedTtcFile", null);
            ExpenseClaim latestPaid = claimRepository.findById(claim.getId()).orElseThrow();
            byte[] asciiMultiPagePdf = archiveVoucherService.generatePdfBytes(latestPaid, true);
            try (PDDocument doc = Loader.loadPDF(asciiMultiPagePdf)) {
                assertTrue(doc.getNumberOfPages() >= 2, "Helvetica 降级模式下仍应正常多页分页渲染");
                String text = new PDFTextStripper().getText(doc);
                assertTrue(text.contains("Page 2"), "Helvetica 续页页眉应安全降级为 ASCII");
            }
        } finally {
            ReflectionTestUtils.setField(ArchiveVoucherService.class, "fontChecked", oldFontChecked);
            ReflectionTestUtils.setField(ArchiveVoucherService.class, "cachedTtfBytes", oldTtf);
            ReflectionTestUtils.setField(ArchiveVoucherService.class, "cachedTtcFile", oldTtc);
        }
    }

    @Test
    void approvalFlowPerItemPriorityShortCircuitMultiItemR013AndDashboardFunnelAccuracy() {
        // 1. 多明细审批流先按单明细优先级短路再跨明细聚合，且最高管控等级规则胜出
        ApprovalFlowRule exemptRule = approvalFlowRuleRepository.save(
                ApprovalFlowRule.create("测试交通绿色通道", 3L, 1L, BigDecimal.ZERO, false, false, 5, true)
        );
        ApprovalFlowRule finRule = approvalFlowRuleRepository.save(
                ApprovalFlowRule.create("测试财务单控流", 3L, 2L, BigDecimal.ZERO, false, true, 10, true)
        );
        ApprovalFlowRule dirRule = approvalFlowRuleRepository.save(
                ApprovalFlowRule.create("测试总监单控流", 3L, 3L, BigDecimal.ZERO, true, false, 20, true)
        );
        ApprovalFlowRule bothRule = approvalFlowRuleRepository.save(
                ApprovalFlowRule.create("测试双控最高流", 3L, 4L, BigDecimal.ZERO, true, true, 6, true)
        );
        try {
            List<ClaimItem> twoTraffic = List.of(
                    ClaimItem.create(1L, 1L, new BigDecimal("3000.00"), "去程机票", LocalDate.now()),
                    ClaimItem.create(1L, 1L, new BigDecimal("3000.00"), "返程机票", LocalDate.now())
            );
            ApprovalFlowService.MatchedFlow flow = approvalFlowService.matchForClaim(
                    3L, 1L, new BigDecimal("6000.00"), twoTraffic
            );
            assertEquals("测试交通绿色通道", flow.flowName());
            assertFalse(flow.requireDirector(), "高优先级单明细规则短路命中后不应再被低优先级大额规则叠加");

            List<ClaimItem> threeItems = List.of(
                    ClaimItem.create(1L, 2L, new BigDecimal("100.00"), "餐饮", LocalDate.now()),
                    ClaimItem.create(1L, 3L, new BigDecimal("100.00"), "住宿", LocalDate.now()),
                    ClaimItem.create(1L, 4L, new BigDecimal("100.00"), "办公", LocalDate.now())
            );
            ApprovalFlowService.MatchedFlow rankedFlow = approvalFlowService.matchForClaim(
                    3L, 2L, new BigDecimal("300.00"), threeItems
            );
            assertEquals("测试双控最高流", rankedFlow.flowName());
            assertTrue(rankedFlow.requireDirector() && rankedFlow.requireFinanceReview());
        } finally {
            approvalFlowRuleRepository.delete(exemptRule);
            approvalFlowRuleRepository.delete(finRule);
            approvalFlowRuleRepository.delete(dirRule);
            approvalFlowRuleRepository.delete(bothRule);
        }

        // 2. 多明细 R013 按 claim_item 类目聚合（主类目交通，次类目餐饮仍检出近 7 天餐饮拆单）
        AppUser emp = userRepository.findByUsername("employee").orElseThrow();
        ExpenseClaim priorMeal = claimRepository.save(ExpenseClaim.create(
                "BXR13A" + UUID.randomUUID().toString().substring(0, 6).toUpperCase(),
                emp.getId(), 2L, "拆单测试历史餐饮单", new BigDecimal("180.00")
        ));
        claimItemRepository.save(ClaimItem.create(priorMeal.getId(), 2L, new BigDecimal("180.00"), "历史餐饮", LocalDate.now()));

        ExpenseClaim multiClaim = claimRepository.save(ExpenseClaim.create(
                "BXR13B" + UUID.randomUUID().toString().substring(0, 6).toUpperCase(),
                emp.getId(), 1L, "拆单测试多明细含餐饮单", new BigDecimal("250.00")
        ));
        claimItemRepository.save(ClaimItem.create(multiClaim.getId(), 1L, new BigDecimal("100.00"), "交通", LocalDate.now()));
        claimItemRepository.save(ClaimItem.create(multiClaim.getId(), 2L, new BigDecimal("150.00"), "餐饮", LocalDate.now()));

        InvoiceRecord inv = InvoiceRecord.fromFile(multiClaim.getId(), "k", UUID.randomUUID().toString().replace("-", "") + "0".repeat(32), "image/png", "m.png");
        inv.applyRecognition(new InvoiceRecord.RecognitionFields(
                "", "2631" + System.nanoTime() % 100000000L, LocalDate.now(ZoneId.of("Asia/Shanghai")),
                "合规商户", "91310000S9", "星澜科技", "91310000MOCK00001X",
                new BigDecimal("235.85"), new BigDecimal("14.15"), new BigDecimal("250.00")
        ), "#r13multi-" + UUID.randomUUID());

        RiskContextService.EvaluationResult eval = riskContextService.evaluateClaim(multiClaim, List.of(inv), false, "TEST");
        assertTrue(eval.outcome().hits().stream().anyMatch(h -> "R013".equals(h.code())),
                "多明细中非主类目餐饮累计 180+150=330 > 240 应精准命中 R013");

        // 3. Dashboard 风控漏斗不将 RECOGNIZING 或 PENDING_FINANCE(risk_score=0) 误算入直通数
        dashboardService.evictDashboardCache();
        // priorMeal 与 multiClaim 当前均为 RECOGNIZING 且 riskScore=0，手动验证 SQL 聚合中 RECOGNIZING 的 auto_pass_cnt 必为 0
        List<Object[]> funnelRows = claimRepository.aggregateStatusFunnelScoped(null);
        for (Object[] row : funnelRows) {
            String st = String.valueOf(row[0]);
            long autoPassCnt = ((Number) row[4]).longValue();
            if (ExpenseClaim.RECOGNIZING.equals(st) || ExpenseClaim.PENDING_FINANCE.equals(st)) {
                assertEquals(0L, autoPassCnt, st + " 状态严禁计入自动直通数");
            }
        }
    }

    @Test
    void paginationSixDigitClaimNoStaleTimeoutGuardDebounceOrderSseCapAndMongoTtl() throws Exception {
        // 1. 6 位序列单号（总长 16 位）
        String no1 = claimNumberService.next();
        assertEquals(16, no1.length(), "扩展至 6 位序列后单号应为 16 位: " + no1);

        // 2. SseNotificationHub 单用户最大连接数上限与原子清理
        Long testUid = 777_666L;
        for (int i = 0; i < 8; i++) {
            sseNotificationHub.connect(testUid);
        }
        Map<?, List<?>> emittersMap = (Map<?, List<?>>) ReflectionTestUtils.getField(sseNotificationHub, "emitters");
        assertNotNull(emittersMap);
        assertEquals(5, emittersMap.get(testUid).size(), "单用户活跃 SSE 连接数应受限为 5");
        sseNotificationHub.disconnectLocally(testUid);
        assertFalse(emittersMap.containsKey(testUid));

        // 3. 参数校验失败不得消耗提单防抖窗口
        String empToken = loginToken("employee", "Test123456", "10.20.3.1");
        AppUser emp = userRepository.findByUsername("employee").orElseThrow();
        redis.delete("submit:debounce:" + emp.getId());

        String uploadRes = mockMvc.perform(multipart("/api/files")
                        .file(new MockMultipartFile("file", "debounce-ok.png", "image/png", PNG))
                        .header("Authorization", "Bearer " + empToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String fileId = uploadRes.replaceAll("(?s).*\"id\":(\\d+).*", "$1");

        // 故意提交金额与明细之和不相等的无效单据 -> 400
        mockMvc.perform(post("/api/claims")
                        .header("Authorization", "Bearer " + empToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expenseTypeId":2,"reason":"校验顺序测试明细金额不一致","claimAmount":100.00,"fileIds":[%s],
                                 "items":[{"expenseTypeId":2,"amount":50.00,"description":"差额明细"}]}
                                """.formatted(fileId)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("多明细金额之和")));

        // 立刻修正后重新提交 -> 必须成功，不得被防抖误伤
        String createdRes = mockMvc.perform(post("/api/claims")
                        .header("Authorization", "Bearer " + empToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expenseTypeId":2,"reason":"校验顺序修正后立刻提交成功","claimAmount":88.00,"fileIds":[%s]}
                                """.formatted(fileId)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        Long createdClaimId = Long.parseLong(createdRes.replaceAll("(?s).*\"id\":(\\d+).*", "$1"));
        redis.delete("submit:debounce:" + emp.getId());

        // 4. retryRecognition 推进 updatedAt 后，旧延迟超时消息被安全忽略
        ExpenseClaim retryClaim = claimRepository.save(ExpenseClaim.create(
                "BXRTY" + UUID.randomUUID().toString().substring(0, 7).toUpperCase(),
                emp.getId(), 2L, "重识防旧超时消息误杀测试单", new BigDecimal("88.00")
        ));
        Instant oldMsgTime = Instant.now().minusSeconds(120);
        mockMvc.perform(post("/api/claims/" + retryClaim.getId() + "/retry-recognition")
                        .header("Authorization", "Bearer " + empToken))
                .andExpect(status().isOk());
        recognitionService.timeout(retryClaim.getId(), oldMsgTime);
        assertEquals(ExpenseClaim.RECOGNIZING, claimRepository.findById(retryClaim.getId()).orElseThrow().getStatus(),
                "早于 retryRecognition 的旧超时消息不应误把单据标记为识别超时");

        // 5. 分页接口验证：/api/finance/history、/api/finance/payments/batches、/api/notifications
        String finToken = loginToken("finance", "Test123456", "10.20.3.2");
        mockMvc.perform(get("/api/finance/history?page=0&size=5").header("Authorization", "Bearer " + finToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items").isArray())
                .andExpect(jsonPath("$.data.size").value(5));

        mockMvc.perform(get("/api/finance/payments/batches?page=0&size=5").header("Authorization", "Bearer " + finToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items").isArray())
                .andExpect(jsonPath("$.data.size").value(5));

        Notice unreadNotice = notificationRepository.save(Notice.create(emp.getId(), createdClaimId, "分页未读通知测试"));
        try {
            mockMvc.perform(get("/api/notifications?page=0&size=5&unreadOnly=true")
                            .header("Authorization", "Bearer " + empToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.items").isArray())
                    .andExpect(jsonPath("$.data.total", greaterThanOrEqualTo(1)));
        } finally {
            notificationRepository.deleteById(unreadNotice.getId());
        }

        // 6. AI Copilot & 个人票夹预识别滑动窗口限流验证
        String copilotRateKey = "rate:ai:copilot:" + emp.getId();
        redis.delete(copilotRateKey);
        try {
            for (int i = 0; i < 10; i++) {
                mockMvc.perform(post("/api/claims/" + createdClaimId + "/ai-copilot")
                                .header("Authorization", "Bearer " + empToken))
                        .andExpect(status().isOk());
            }
            mockMvc.perform(post("/api/claims/" + createdClaimId + "/ai-copilot")
                            .header("Authorization", "Bearer " + empToken))
                    .andExpect(status().isTooManyRequests());
        } finally {
            redis.delete(copilotRateKey);
        }

        // 个人票夹上传同样受 rate:ai:pre-recognize 15次/60s 限流保护（不可绕过 DeepSeek 额度防护）
        String preRateKey = "rate:ai:pre-recognize:" + emp.getId();
        String uploadRateKey = "rate:upload:" + emp.getId();
        redis.delete(preRateKey);
        redis.delete(uploadRateKey);
        try {
            long now = System.currentTimeMillis();
            for (int i = 0; i < 15; i++) {
                redis.opsForZSet().add(preRateKey, "seed-" + i, now - i);
            }
            byte[] uniquePng = new byte[PNG.length + 16];
            System.arraycopy(PNG, 0, uniquePng, 0, PNG.length);
            byte[] salt = UUID.randomUUID().toString().substring(0, 16).getBytes(StandardCharsets.US_ASCII);
            System.arraycopy(salt, 0, uniquePng, PNG.length, 16);
            mockMvc.perform(multipart("/api/wallet/upload")
                            .file(new MockMultipartFile("file", "wallet-limit.png", "image/png", uniquePng))
                            .header("Authorization", "Bearer " + empToken))
                    .andExpect(status().isTooManyRequests());
        } finally {
            redis.delete(preRateKey);
            redis.delete(uploadRateKey);
        }

        // 7. MongoDB 三大审计集合 TTL 索引存在性校验
        for (String col : List.of("invoice_recognition", "risk_audit_snapshot", "system_audit_log")) {
            List<IndexInfo> indexes = mongoTemplate.indexOps(col).getIndexInfo();
            assertTrue(indexes.stream().anyMatch(idx -> idx.getExpireAfter().isPresent()
                    && idx.getExpireAfter().get().toDays() >= 180), col + " 必须配置 TTL 自动过期索引");
        }
    }

    private static String invokeResolveClientIp(MockHttpServletRequest request) {
        return ReflectionTestUtils.invokeMethod(
                com.hebao.auth.AuthController.class, "resolveClientIp", request);
    }

    private static byte[] createPdfWithEmptySignatureDict() throws Exception {
        try (PDDocument doc = new PDDocument();
             ArchiveVoucherService.FontBundle fonts = ArchiveVoucherService.loadCjkFont(doc);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                String[] lines = {
                        "电子发票（普通发票）",
                        "发票号码：26319999000011112222",
                        "开票日期：2026年12月10日",
                        "购买方信息 名称：星澜科技 统一社会信用代码/纳税人识别号：91310000MOCK00001X",
                        "销售方信息 名称：示例科技有限公司 统一社会信用代码/纳税人识别号：91310000MOCK00002X",
                        "合计 ￥100.00 ￥6.00",
                        "价税合计（大写）壹佰零陆元整 （小写）￥106.00"
                };
                float y = 740f;
                for (String line : lines) {
                    cs.beginText();
                    cs.setFont(fonts.font(), 10);
                    cs.newLineAtOffset(40, y);
                    cs.showText(line);
                    cs.endText();
                    y -= 24f;
                }
            }
            // 伪造一个空 /Sig 字典（无 /ByteRange 与 /Contents）
            PDAcroForm form = new PDAcroForm(doc);
            doc.getDocumentCatalog().setAcroForm(form);
            PDSignatureField sigField = new PDSignatureField(form);
            COSDictionary emptySig = new COSDictionary();
            emptySig.setItem(COSName.TYPE, COSName.SIG);
            sigField.getCOSObject().setItem(COSName.V, emptySig);
            form.getFields().add(sigField);
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] createPdfWithForgedUnsignedByteRangeGap() throws Exception {
        byte[] base;
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.beginText();
                cs.setFont(new org.apache.pdfbox.pdmodel.font.PDType1Font(
                        org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA), 10);
                cs.newLineAtOffset(40, 720);
                cs.showText("Forged unsigned middle payload");
                cs.endText();
            }
            PDAcroForm form = new PDAcroForm(doc);
            doc.getDocumentCatalog().setAcroForm(form);
            PDSignatureField sigField = new PDSignatureField(form);
            COSDictionary sig = new COSDictionary();
            sig.setItem(COSName.TYPE, COSName.SIG);
            sig.setItem(COSName.CONTENTS, new org.apache.pdfbox.cos.COSString(new byte[]{1, 2, 3, 4}));
            org.apache.pdfbox.cos.COSArray br = new org.apache.pdfbox.cos.COSArray();
            br.add(org.apache.pdfbox.cos.COSInteger.get(0));
            br.add(org.apache.pdfbox.cos.COSInteger.get(10));
            br.add(org.apache.pdfbox.cos.COSInteger.get(999999));
            br.add(org.apache.pdfbox.cos.COSInteger.get(20));
            sig.setItem(COSName.BYTERANGE, br);
            sigField.getCOSObject().setItem(COSName.V, sig);
            form.getFields().add(sigField);
            doc.save(out);
            base = out.toByteArray();
        }
        // 将占位符 999999 精准替换为 (base.length - 20) 使 signedEnd == base.length 但中间全为未签名对象
        String raw = new String(base, StandardCharsets.ISO_8859_1);
        String targetStart2 = String.format("%6d", base.length - 20);
        return raw.replace("999999", targetStart2).getBytes(StandardCharsets.ISO_8859_1);
    }

    private String loginToken(String username, String password, String ip) throws Exception {
        String body = mockMvc.perform(post("/api/auth/login")
                        .header("X-Forwarded-For", ip)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return body.replaceAll("(?s).*\"token\":\"([^\"]+)\".*", "$1");
    }
}

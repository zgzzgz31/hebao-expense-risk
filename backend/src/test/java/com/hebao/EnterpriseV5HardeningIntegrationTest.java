package com.hebao;

import com.hebao.admin.ApprovalFlowService;
import com.hebao.admin.DemoDataSeederService;
import com.hebao.admin.DepartmentBudgetService;
import com.hebao.claim.ClaimItem;
import com.hebao.claim.ClaimMessage;
import com.hebao.claim.ClaimNumberService;
import com.hebao.claim.ExpenseClaim;
import com.hebao.claim.ExpenseClaimRepository;
import com.hebao.claim.InvoiceRecord;
import com.hebao.claim.InvoiceRecordRepository;
import com.hebao.claim.RiskHitRecord;
import com.hebao.claim.RiskHitRepository;
import com.hebao.common.BusinessException;
import com.hebao.common.DataMaskingUtil;
import com.hebao.common.RedisRateLimiter;
import com.hebao.config.MinioProperties;
import com.hebao.config.RabbitConfig;
import com.hebao.file.ArchiveVoucherService;
import com.hebao.file.OrphanFileCleanup;
import com.hebao.file.UploadedFile;
import com.hebao.file.UploadedFileRepository;
import com.hebao.notify.SseNotificationHub;
import com.hebao.recognition.RecognitionService;
import com.hebao.risk.DynamicSpelRuleEvaluator;
import com.hebao.risk.RiskEngine;
import com.hebao.risk.RiskLevel;
import com.hebao.user.AppUser;
import com.hebao.user.AppUserRepository;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import io.minio.BucketExistsArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.StatObjectArgs;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureObservability
class EnterpriseV5HardeningIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private RedisRateLimiter rateLimiter;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private ClaimNumberService claimNumberService;

    @Autowired
    private ExpenseClaimRepository claimRepository;

    @Autowired
    private InvoiceRecordRepository invoiceRepository;

    @Autowired
    private RiskHitRepository riskHitRepository;

    @Autowired
    private UploadedFileRepository uploadedFileRepository;

    @Autowired
    private OrphanFileCleanup orphanFileCleanup;

    @Autowired
    private MinioClient minioClient;

    @Autowired
    private MinioProperties minioProperties;

    @Autowired
    private ArchiveVoucherService archiveVoucherService;

    @Autowired
    private ApprovalFlowService approvalFlowService;

    @Autowired
    private DepartmentBudgetService departmentBudgetService;

    @Autowired
    private DynamicSpelRuleEvaluator spelEvaluator;

    @Autowired
    private AppUserRepository userRepository;

    @Autowired
    private RecognitionService recognitionService;

    @Autowired
    private RabbitTemplate rabbitTemplate;

    @Autowired
    private SseNotificationHub sseNotificationHub;

    @Test
    void zsetSlidingWindowRateLimiterPreventsBoundaryBurstAndSlidesCleanly() {
        String key = "test:rate:zset:" + UUID.randomUUID();
        long t0 = 1_700_000_000_000L;
        // 60s 窗口最多 3 次：在 50s、55s、59s 各请求 1 次
        assertDoesNotThrow(() -> rateLimiter.checkLimitAt(key, 3, 60_000L, t0 + 50_000L));
        assertDoesNotThrow(() -> rateLimiter.checkLimitAt(key, 3, 60_000L, t0 + 55_000L));
        assertDoesNotThrow(() -> rateLimiter.checkLimitAt(key, 3, 60_000L, t0 + 59_000L));

        // 固定窗口在 61s 会重置放行导致双倍突发，而真 ZSET 滑动窗口在 61s 仍统计 [1s, 61s] 内已有 3 次，严格拒绝！
        BusinessException blocked = assertThrows(BusinessException.class,
                () -> rateLimiter.checkLimitAt(key, 3, 60_000L, t0 + 61_000L));
        assertEquals(429, blocked.getCode());

        // 推进到 111s 时，50s 的请求已滑出 [51s, 111s] 窗口，新的请求被放行
        assertDoesNotThrow(() -> rateLimiter.checkLimitAt(key, 3, 60_000L, t0 + 111_000L));
        redis.delete(key);
    }

    @Test
    void r006CatchesBlankBuyerAndR004HandlesMultiItemTravelClaimAccurately() {
        RiskEngine engine = new RiskEngine();

        // P0-4: 空购方抬头不再 0 风险直通，触发 R006 MANUAL
        RiskEngine.InvoiceFact noBuyer = new RiskEngine.InvoiceFact(
                10L, "#7788", "7788", LocalDate.of(2026, 12, 10),
                "91310000MOCK00002X", null, new BigDecimal("88.00")
        );
        RiskEngine.Outcome blankBuyerOutcome = engine.evaluate(new RiskEngine.Context(
                new BigDecimal("88.00"), new BigDecimal("200.00"), "星澜科技",
                new BigDecimal("0.20"), 3, 5, new BigDecimal("5000.00"),
                true, false, false, false, 1,
                List.of(noBuyer), List.of()
        ));
        assertEquals(RiskLevel.MANUAL, blankBuyerOutcome.level());
        assertTrue(blankBuyerOutcome.hits().stream().anyMatch(h -> "R006".equals(h.code())));

        // P0-7: 合规多明细差旅单（餐饮 150 <= 200 + 住宿 700 <= 800，总额 850）不应被首项餐饮 200 限额误杀
        List<RiskEngine.ItemLimitFact> compliantItems = List.of(
                new RiskEngine.ItemLimitFact(2L, "餐饮", new BigDecimal("150.00"), new BigDecimal("200.00")),
                new RiskEngine.ItemLimitFact(3L, "住宿", new BigDecimal("700.00"), new BigDecimal("800.00"))
        );
        RiskEngine.InvoiceFact hotelAndMealInv = new RiskEngine.InvoiceFact(
                11L, "#7789", "7789", LocalDate.of(2026, 12, 10),
                "91310000MOCK00002X", "星澜科技", new BigDecimal("850.00"),
                "sha-multi-ok", "91310000MOCK00001X", new BigDecimal("801.89"), new BigDecimal("48.11"), 0, null
        );
        RiskEngine.Outcome multiPass = engine.evaluate(new RiskEngine.Context(
                new BigDecimal("850.00"), new BigDecimal("200.00"), "星澜科技",
                new BigDecimal("0.20"), 3, 5, new BigDecimal("5000.00"),
                true, false, false, false, 1,
                List.of(hotelAndMealInv), List.of(), "91310000MOCK00001X", 180, false, false,
                false, false, 0L, BigDecimal.ZERO, false, "餐饮/住宿", compliantItems
        ));
        assertEquals(RiskLevel.PASS, multiPass.level());

        // 但若其中某一项超标（餐饮 300 > 240 上限，哪怕总额 700 <= 1000），仍精准拦截 R004 REJECT
        List<RiskEngine.ItemLimitFact> sneakyOverItems = List.of(
                new RiskEngine.ItemLimitFact(2L, "餐饮", new BigDecimal("300.00"), new BigDecimal("200.00")),
                new RiskEngine.ItemLimitFact(3L, "住宿", new BigDecimal("400.00"), new BigDecimal("800.00"))
        );
        RiskEngine.Outcome sneakyReject = engine.evaluate(new RiskEngine.Context(
                new BigDecimal("700.00"), new BigDecimal("200.00"), "星澜科技",
                new BigDecimal("0.20"), 3, 5, new BigDecimal("5000.00"),
                true, false, false, false, 1,
                List.of(hotelAndMealInv), List.of(), "91310000MOCK00001X", 180, false, false,
                false, false, 0L, BigDecimal.ZERO, false, "餐饮/住宿", sneakyOverItems
        ));
        assertEquals(RiskLevel.REJECT, sneakyReject.level());
        assertTrue(sneakyReject.hits().stream().anyMatch(h -> "R004".equals(h.code())));

        // 多明细审批流匹配不漏掉第 2 项高敏办公大额类目（type=4 >= 800）
        List<ClaimItem> flowItems = List.of(
                ClaimItem.create(1L, 1L, new BigDecimal("100.00"), "市内打车", LocalDate.now()),
                ClaimItem.create(1L, 4L, new BigDecimal("900.00"), "采购打印耗材", LocalDate.now())
        );
        ApprovalFlowService.MatchedFlow matchedFlow = approvalFlowService.matchForClaim(
                3L, 1L, new BigDecimal("1000.00"), flowItems
        );
        assertTrue(matchedFlow.requireFinanceReview());
        assertTrue(matchedFlow.requireDirector());
    }

    @Test
    void longRuleCodePersistsAndDuplicateExceptionClassifierIsExact() {
        AppUser emp = userRepository.findByUsername("employee").orElseThrow();
        ExpenseClaim claim = claimRepository.save(ExpenseClaim.create(
                "BXRULE" + UUID.randomUUID().toString().substring(0, 6).toUpperCase(),
                emp.getId(), 2L, "长规则编码入库校验测试单据", new BigDecimal("99.00")
        ));
        // P0-2: 12 位动态规则编码（原 VARCHAR(8) 会炸 DataIntegrityViolationException 被冤枉为 R001）
        RiskHitRecord saved = riskHitRepository.save(
                RiskHitRecord.create(claim.getId(), null, "CUSTOM_R0012", RiskLevel.MANUAL, "长编码动态规则命中")
        );
        assertEquals("CUSTOM_R0012", saved.getRuleCode());

        assertTrue(RecognitionService.isDuplicateInvoiceConstraint(
                new DataIntegrityViolationException("Duplicate entry for key 'invoice.uk_invoice_occupy'")));
        assertTrue(RecognitionService.isDuplicateInvoiceConstraint(
                new DataIntegrityViolationException("Duplicate entry for key 'invoice.uk_invoice_sha_occupy'")));
        assertFalse(RecognitionService.isDuplicateInvoiceConstraint(
                new DataIntegrityViolationException("Data truncation: Data too long for column 'rule_code'")));
    }

    @Test
    void claimNumberRecoversAfterRedisFlushAndBudgetAutoInitializesAcrossMonths() {
        String todayStr = LocalDate.now(ZoneId.of("Asia/Shanghai")).format(DateTimeFormatter.BASIC_ISO_DATE);
        String firstNo = claimNumberService.next();
        AppUser emp = userRepository.findByUsername("employee").orElseThrow();
        claimRepository.save(ExpenseClaim.create(firstNo, emp.getId(), 1L, "单号自愈基线单据测试", new BigDecimal("50.00")));

        // 模拟 Redis 重启丢失当日序列键
        redis.delete("claim:no:" + todayStr);
        String recoveredNo = claimNumberService.next();
        assertTrue(recoveredNo.compareTo(firstNo) > 0, "Redis 丢键后应从 MySQL MAX(claim_no) 自愈递增: " + firstNo + " -> " + recoveredNo);

        // 跨月预算自动继承初始化（2028-06）
        ExpenseClaim crossMonthClaim = ExpenseClaim.create(
                "BXMTH" + UUID.randomUUID().toString().substring(0, 7).toUpperCase(),
                emp.getId(), 1L, "跨月预算自动初始化测试", new BigDecimal("120.00")
        );
        crossMonthClaim.updateBudgetState("2028-06", ExpenseClaim.BUDGET_NONE);
        claimRepository.save(crossMonthClaim);
        departmentBudgetService.freezeForClaim(crossMonthClaim, emp.getDepartmentId());
        assertEquals(ExpenseClaim.BUDGET_FROZEN, crossMonthClaim.getBudgetState());
        departmentBudgetService.releaseForClaim(crossMonthClaim);
    }

    @Test
    void orphanFileCleanupPreservesHistoricalRejectedInvoiceObjectInMinio() throws Exception {
        AppUser emp = userRepository.findByUsername("employee").orElseThrow();
        String key = "invoices/test-audit-" + UUID.randomUUID() + ".png";
        byte[] png = DemoDataSeederService.renderDemoInvoicePng(
                "BXAUDIT01", "031002400111", "263199001122", LocalDate.of(2026, 12, 10),
                "星澜科技", "91310000MOCK00001X", "测试销方", "91310000MOCK00009X",
                "历史驳回单审计留痕测试", new BigDecimal("100.00"), new BigDecimal("6.00"), new BigDecimal("106.00")
        );
        if (!minioClient.bucketExists(BucketExistsArgs.builder().bucket(minioProperties.bucket()).build())) {
            minioClient.makeBucket(MakeBucketArgs.builder().bucket(minioProperties.bucket()).build());
        }
        minioClient.putObject(PutObjectArgs.builder()
                .bucket(minioProperties.bucket())
                .object(key)
                .stream(new ByteArrayInputStream(png), png.length, -1)
                .contentType("image/png")
                .build());

        UploadedFile uf = UploadedFile.create(key, "a".repeat(64), "image/png", "audit.png", png.length, emp.getId());
        ReflectionTestUtils.setField(uf, "createdAt", Instant.now().minus(48, ChronoUnit.HOURS));
        uf = uploadedFileRepository.save(uf);

        ExpenseClaim rejectedClaim = claimRepository.save(ExpenseClaim.create(
                "BXAUD" + UUID.randomUUID().toString().substring(0, 7).toUpperCase(),
                emp.getId(), 2L, "已驳回但需保留发票影像审计留痕", new BigDecimal("106.00")
        ));
        invoiceRepository.save(InvoiceRecord.fromFile(rejectedClaim.getId(), key, "a".repeat(64), "image/png", "audit.png"));

        // 执行孤儿清理任务：由于 invoice 历史表仍引用该 objectKey，严禁物理删除 MinIO 原件
        orphanFileCleanup.cleanup();
        assertNotNull(minioClient.statObject(StatObjectArgs.builder()
                .bucket(minioProperties.bucket())
                .object(key)
                .build()));
    }

    @Test
    void voucherSanitizesEmojiAndSpelSandboxBlocksStringAmplification() {
        AppUser emp = userRepository.findByUsername("employee").orElseThrow();
        ExpenseClaim emojiClaim = ExpenseClaim.create(
                "BXEMOJI01", emp.getId(), 2L,
                "包含Emoji😀🚀🎉与制表符\t的特殊报销事由测试", new BigDecimal("66.00")
        );
        byte[] pdf = assertDoesNotThrow(() -> archiveVoucherService.generatePdfBytes(emojiClaim));
        assertTrue(pdf.length > 100);

        DynamicSpelRuleEvaluator.DynamicRuleFacts sample = new DynamicSpelRuleEvaluator.DynamicRuleFacts(
                new BigDecimal("500.00"), "餐饮", "加班餐", 1, new BigDecimal("500.00"), "商户", 0
        );
        assertThrows(BusinessException.class, () -> spelEvaluator.dryRun("#reason.repeat(1000000).length() > 0", sample));
        assertThrows(BusinessException.class, () -> spelEvaluator.dryRun("#reason.repeat (50).length() > 0", sample));
        assertThrows(BusinessException.class, () -> spelEvaluator.dryRun("#reason.matches('(a+)+b')", sample));
        assertThrows(BusinessException.class, () -> spelEvaluator.dryRun("#reason.matches ('(a+)+b')", sample));
        assertThrows(BusinessException.class, () -> spelEvaluator.dryRun("T (java.lang.Runtime).getRuntime() != null", sample));
    }

    @Test
    void tokenVersionRevocationIpScopedLoginLockSseSingleUseTicketAndActuatorSecurity() throws Exception {
        String adminToken = loginToken("admin", "Test123456", "10.10.1.1");

        // 1. 创建独立测试用户验证 tokenVersion 吊销与 IP 级防锁号 DoS
        String uname = "u_" + UUID.randomUUID().toString().substring(0, 8);
        AppUser manager = userRepository.findByUsername("manager").orElseThrow();
        String createdBody = mockMvc.perform(post("/api/users")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"%s","displayName":"吊销测试员","role":"EMPLOYEE","departmentId":3,"managerId":%d}
                                """.formatted(uname, manager.getId())))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        Long uid = Long.parseLong(createdBody.replaceAll("(?s).*\"id\":(\\d+).*", "$1"));

        // 恶意 IP 连续 5 次输错密码被锁定 429，但正常办公 IP 仍可正常登录（防恶意锁号 DoS）
        for (int i = 0; i < 5; i++) {
            mockMvc.perform(post("/api/auth/login")
                            .header("X-Forwarded-For", "203.0.113.99")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"username\":\"" + uname + "\",\"password\":\"WrongPass!\"}"))
                    .andExpect(status().isUnauthorized());
        }
        mockMvc.perform(post("/api/auth/login")
                        .header("X-Forwarded-For", "203.0.113.99")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + uname + "\",\"password\":\"Test123456\"}"))
                .andExpect(status().isTooManyRequests());

        // 正常 IP 正常登录成功
        String loginJson = mockMvc.perform(post("/api/auth/login")
                        .header("X-Forwarded-For", "198.51.100.8")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + uname + "\",\"password\":\"Test123456\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String userAccess = extractStr(loginJson, "token");
        String userRefresh = extractStr(loginJson, "refreshToken");

        // 2. 一次性 30s SSE Ticket：首次握手 200，二次重放立即 401
        String ticketJson = mockMvc.perform(post("/api/events/ticket")
                        .header("Authorization", "Bearer " + userAccess))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ticket").isNotEmpty())
                .andReturn().getResponse().getContentAsString();
        String sseTicket = extractStr(ticketJson, "ticket");

        mockMvc.perform(get("/api/events/stream").param("ticket", sseTicket))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/events/stream").param("ticket", sseTicket))
                .andExpect(status().isUnauthorized());

        // 3. 管理员停用账号 -> tokenVersion 递增 -> 存量 AccessToken 与 RefreshToken 秒级全吊销
        mockMvc.perform(put("/api/users/" + uid + "/status")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + userAccess))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + userRefresh + "\"}"))
                .andExpect(status().isUnauthorized());

        // 4. Actuator Health 未授权不暴露内部组件详情，管理员携带令牌可见 MinIO 健康详情；Prometheus 输出分位桶
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.components").doesNotExist());

        mockMvc.perform(get("/actuator/health").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.components.minio.status").value("UP"));

        mockMvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("http_server_requests_seconds_bucket")))
                .andExpect(content().string(containsString("hebao_claims_submitted_total")))
                .andExpect(content().string(containsString("hebao_risk_hits_total")));
    }

    @Test
    void demoSeederUploadsMinioImagesAndRbacVisibilityAndMaskingAreEnforced() throws Exception {
        String adminToken = loginToken("admin", "Test123456", "10.10.2.1");
        String finToken = loginToken("finance", "Test123456", "10.10.2.2");
        String mgrToken = loginToken("manager", "Test123456", "10.10.2.3");
        String empToken = loginToken("employee", "Test123456", "10.10.2.4");

        // 一键初始化演示数据：同步生成 MinIO 电子票 PNG + MongoDB 报文
        mockMvc.perform(post("/api/admin/seed-demo").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk());

        ExpenseClaim paidDemo = claimRepository.findByClaimNo("BXDEMO001").orElseThrow();
        InvoiceRecord demoInv = invoiceRepository.findByClaimId(paidDemo.getId()).get(0);

        // P0-6: 演示单据打开原件不再报 500，返回真实 PNG 图像流
        mockMvc.perform(get("/api/claims/" + paidDemo.getId() + "/invoices/" + demoInv.getId() + "/file")
                        .header("Authorization", "Bearer " + empToken))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.IMAGE_PNG));

        // P1-4: 员工查看详情、MongoDB 识票报文与风控快照时，税号与打款流水号均已脱敏；财务查看为明文
        mockMvc.perform(get("/api/claims/" + paidDemo.getId()).header("Authorization", "Bearer " + empToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.paymentRef").value(DataMaskingUtil.maskBankRef("CCB-20261201-001")));

        mockMvc.perform(get("/api/claims/" + paidDemo.getId()).header("Authorization", "Bearer " + finToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.paymentRef").value("CCB-20261201-001"));

        String snapJson1 = mockMvc.perform(get("/api/claims/" + paidDemo.getId() + "/audit-snapshots").header("Authorization", "Bearer " + empToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].id").isNotEmpty())
                .andExpect(content().string(not(containsString("91310000MOCK00001X"))))
                .andReturn().getResponse().getContentAsString();
        Thread.sleep(25L);
        String snapJson2 = mockMvc.perform(get("/api/claims/" + paidDemo.getId() + "/audit-snapshots").header("Authorization", "Bearer " + empToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertEquals(extractStr(snapJson1, "createdAt"), extractStr(snapJson2, "createdAt"),
                "脱敏返回审计快照时严禁篡改历史 createdAt 时间戳");

        // P1-4: 员工下载电子归档凭证 PDF 时银行流水号已脱敏，财务下载则为完整归档流水号
        byte[] empVoucherBytes = mockMvc.perform(get("/api/claims/" + paidDemo.getId() + "/voucher")
                        .header("Authorization", "Bearer " + empToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        try (PDDocument empPdf = Loader.loadPDF(empVoucherBytes)) {
            String empPdfText = new PDFTextStripper().getText(empPdf);
            assertTrue(empPdfText.contains(DataMaskingUtil.maskBankRef("CCB-20261201-001")));
            assertFalse(empPdfText.contains("CCB-20261201-001"));
        }
        byte[] finVoucherBytes = mockMvc.perform(get("/api/claims/" + paidDemo.getId() + "/voucher")
                        .header("Authorization", "Bearer " + finToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        try (PDDocument finPdf = Loader.loadPDF(finVoucherBytes)) {
            String finPdfText = new PDFTextStripper().getText(finPdf);
            assertTrue(finPdfText.contains("CCB-20261201-001"));
        }

        // P1-4: 财务在「财务审核台-已流转与归档记录」与「报销中心」均可正常点开 PENDING_MANAGER 及 REJECTED 单据详情（不再报 403）
        ExpenseClaim pendingMgrDemo = claimRepository.findByClaimNo("BXDEMO008").orElseThrow();
        ExpenseClaim rejectedDemo = claimRepository.findByClaimNo("BXDEMO017").orElseThrow();
        mockMvc.perform(get("/api/claims/" + pendingMgrDemo.getId()).header("Authorization", "Bearer " + finToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.claimNo").value("BXDEMO008"));
        mockMvc.perform(get("/api/claims/" + rejectedDemo.getId()).header("Authorization", "Bearer " + finToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.claimNo").value("BXDEMO017"));

        // P1-4: 财务在报销中心分页列表可见全公司业务单据
        mockMvc.perform(get("/api/claims/page?page=0&size=20").header("Authorization", "Bearer " + finToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total", greaterThan(10)));

        // P1-4: 基层主管（研发部 manager）在驾驶舱仅能看到本部门预算（1个部门），管理员看到全部门（>=6个部门）
        mockMvc.perform(get("/api/stats/dashboard").header("Authorization", "Bearer " + mgrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.departmentBudgets.length()").value(1));

        mockMvc.perform(get("/api/stats/dashboard").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.departmentBudgets.length()", greaterThan(3)));
    }

    @Test
    void financeConfirmFullEditCanClearHallucinatedFields() throws Exception {
        AppUser emp = userRepository.findByUsername("employee").orElseThrow();
        ExpenseClaim claim = ExpenseClaim.create(
                "BXCLR" + UUID.randomUUID().toString().substring(0, 7).toUpperCase(),
                emp.getId(), 2L, "财务清空大模型误识别字段核验测试", new BigDecimal("106.00")
        );
        claim.moveTo(ExpenseClaim.PENDING_FINANCE, "待财务核对误识发票代码");
        claim = claimRepository.save(claim);

        String uniqueInvNo = "2631" + String.valueOf(System.nanoTime()).substring(5, 13);
        InvoiceRecord inv = InvoiceRecord.fromFile(claim.getId(), "demo/BXDEMO001.png", UUID.randomUUID().toString().replace("-", "") + "0".repeat(32), "image/png", "clr.png");
        inv.applyRecognition(new InvoiceRecord.RecognitionFields(
                "HALLUCINATED_CODE",
                uniqueInvNo,
                LocalDate.now(ZoneId.of("Asia/Shanghai")),
                "测试餐饮店",
                "91310000MOCK00099X",
                "星澜科技",
                "91310000MOCK00001X",
                new BigDecimal("100.00"),
                new BigDecimal("6.00"),
                new BigDecimal("106.00")
        ), "HALLUCINATED_CODE#" + uniqueInvNo);
        inv.markOccupied();
        inv = invoiceRepository.save(inv);

        String finToken = loginToken("finance", "Test123456", "10.10.3.1");
        mockMvc.perform(post("/api/finance/claims/" + claim.getId() + "/confirm")
                        .header("Authorization", "Bearer " + finToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "invoices": [{
                                    "invoiceId": %d,
                                    "invoiceCode": null,
                                    "invoiceNumber": "%s",
                                    "invoiceDate": "%s",
                                    "sellerName": "测试餐饮店",
                                    "sellerTaxNo": "91310000MOCK00099X",
                                    "buyerName": "星澜科技",
                                    "buyerTaxNo": "91310000MOCK00001X",
                                    "amount": 100.00,
                                    "tax": 6.00,
                                    "total": 106.00,
                                    "fullEdit": true
                                  }]
                                }
                                """.formatted(inv.getId(), uniqueInvNo, LocalDate.now(ZoneId.of("Asia/Shanghai")))))
                .andExpect(status().isOk());

        InvoiceRecord updated = invoiceRepository.findById(inv.getId()).orElseThrow();
        assertTrue(updated.isConfirmed());
        assertNull(updated.getConfirmedCode());
        assertNull(updated.effectiveCode());

        // 若财务误将另一笔单据的发票号改成了已被占用的票号，应优雅返回 400 重复报销提示而非 500
        ExpenseClaim dupClaim = ExpenseClaim.create(
                "BXDUP" + UUID.randomUUID().toString().substring(0, 7).toUpperCase(),
                emp.getId(), 2L, "财务修改撞唯一占用索引返回400测试", new BigDecimal("106.00")
        );
        dupClaim.moveTo(ExpenseClaim.PENDING_FINANCE, "待财务核对");
        dupClaim = claimRepository.save(dupClaim);
        InvoiceRecord dupInv = invoiceRepository.save(InvoiceRecord.fromFile(
                dupClaim.getId(), "demo/BXDEMO001.png",
                UUID.randomUUID().toString().replace("-", "") + "1".repeat(32), "image/png", "dup.png"
        ));
        mockMvc.perform(post("/api/finance/claims/" + dupClaim.getId() + "/confirm")
                        .header("Authorization", "Bearer " + finToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "invoices": [{
                                    "invoiceId": %d,
                                    "invoiceCode": null,
                                    "invoiceNumber": "%s",
                                    "invoiceDate": "%s",
                                    "sellerName": "测试餐饮店",
                                    "sellerTaxNo": "91310000MOCK00099X",
                                    "buyerName": "星澜科技",
                                    "buyerTaxNo": "91310000MOCK00001X",
                                    "amount": 100.00,
                                    "tax": 6.00,
                                    "total": 106.00,
                                    "fullEdit": true
                                  }]
                                }
                                """.formatted(dupInv.getId(), uniqueInvNo, LocalDate.now(ZoneId.of("Asia/Shanghai")))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("重复报销")));
    }

    @Test
    void employeeCanWithdrawStageOnePendingManagerClaimAndDlqReplaySelfHealsFailedClaim() throws Exception {
        AppUser emp = userRepository.findByUsername("employee").orElseThrow();
        AppUser mgr = userRepository.findByUsername("manager").orElseThrow();
        AppUser dir = userRepository.findByUsername("director").orElseThrow();
        String empToken = loginToken("employee", "Test123456", "10.10.4.1");
        String adminToken = loginToken("admin", "Test123456", "10.10.4.2");

        // 1. 一级主管未审前（PENDING_MANAGER, approvalStage=1）申请人主动撤回必须成功并释放冻结预算（修复原 ClaimStatus 409 Bug）
        ExpenseClaim stage1Claim = ExpenseClaim.create(
                "BXCANC" + UUID.randomUUID().toString().substring(0, 6).toUpperCase(),
                emp.getId(), 2L, "一级主管未审前主动撤回状态机流转验证", new BigDecimal("88.00")
        );
        departmentBudgetService.freezeForClaim(stage1Claim, emp.getDepartmentId());
        stage1Claim.moveTo(ExpenseClaim.PENDING_MANAGER, null);
        stage1Claim.assignApprover(mgr.getId(), 1);
        stage1Claim = claimRepository.save(stage1Claim);

        mockMvc.perform(post("/api/claims/" + stage1Claim.getId() + "/cancel")
                        .header("Authorization", "Bearer " + empToken))
                .andExpect(status().isOk());
        ExpenseClaim afterCancel = claimRepository.findById(stage1Claim.getId()).orElseThrow();
        assertEquals(ExpenseClaim.CANCELLED, afterCancel.getStatus());
        assertEquals(ExpenseClaim.BUDGET_RELEASED, afterCancel.getBudgetState());

        // 二级总监复核阶段（approvalStage=2）禁止申请人撤回
        ExpenseClaim stage2Claim = ExpenseClaim.create(
                "BXCAN2" + UUID.randomUUID().toString().substring(0, 6).toUpperCase(),
                emp.getId(), 2L, "二级总监复核阶段禁止申请人撤回验证", new BigDecimal("88.00")
        );
        stage2Claim.moveTo(ExpenseClaim.PENDING_MANAGER, null);
        stage2Claim.assignApprover(dir.getId(), 2);
        stage2Claim = claimRepository.save(stage2Claim);
        mockMvc.perform(post("/api/claims/" + stage2Claim.getId() + "/cancel")
                        .header("Authorization", "Bearer " + empToken))
                .andExpect(status().isBadRequest());

        // 2. DLQ 死信重放自愈验证：识票重试耗尽转 PENDING_FINANCE 后，管理员一键重放死信队列能自动重置并完成识票落库
        String objKey = "invoices/test-dlq-" + UUID.randomUUID() + ".png";
        byte[] png = DemoDataSeederService.renderDemoInvoicePng(
                "BXDLQ01", "031002400111", "26318800" + String.valueOf(System.nanoTime()).substring(7, 11),
                LocalDate.now(ZoneId.of("Asia/Shanghai")), "星澜科技", "91310000MOCK00001X",
                "测试餐饮商户", "91310000MOCK00077X", "死信队列原路由重放自愈测试",
                new BigDecimal("83.02"), new BigDecimal("4.98"), new BigDecimal("88.00")
        );
        if (!minioClient.bucketExists(BucketExistsArgs.builder().bucket(minioProperties.bucket()).build())) {
            minioClient.makeBucket(MakeBucketArgs.builder().bucket(minioProperties.bucket()).build());
        }
        minioClient.putObject(PutObjectArgs.builder()
                .bucket(minioProperties.bucket())
                .object(objKey)
                .stream(new ByteArrayInputStream(png), png.length, -1)
                .contentType("image/png")
                .build());

        ExpenseClaim dlqClaim = claimRepository.save(ExpenseClaim.create(
                "BXDLQ" + UUID.randomUUID().toString().substring(0, 7).toUpperCase(),
                emp.getId(), 2L, "死信队列原路由重放自愈验证单据", new BigDecimal("88.00")
        ));
        InvoiceRecord dlqInv = invoiceRepository.save(InvoiceRecord.fromFile(
                dlqClaim.getId(), objKey, UUID.randomUUID().toString().replace("-", "") + "d".repeat(32), "image/png", "dlq.png"
        ));

        ClaimMessage deadMsg = ClaimMessage.of(dlqClaim.getId(), "RECOGNIZE");
        recognitionService.onDlqExhausted(deadMsg, new RuntimeException("模拟 VLM 429 限流耗尽"));
        assertEquals(ExpenseClaim.PENDING_FINANCE, claimRepository.findById(dlqClaim.getId()).orElseThrow().getStatus());
        assertNull(invoiceRepository.findById(dlqInv.getId()).orElseThrow().getRecognizedTotal());

        rabbitTemplate.convertAndSend(RabbitConfig.DLX_EXCHANGE, "recognize.dlq", deadMsg, m -> {
            m.getMessageProperties().setHeader("x-original-routingKey", "recognize");
            m.getMessageProperties().setHeader("x-exception-message", "429 Too Many Requests");
            return m;
        });

        mockMvc.perform(post("/api/admin/mq/dlq/replay-all")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.replayed", greaterThan(0)));

        long deadline = System.currentTimeMillis() + 5_000L;
        InvoiceRecord healedInv = null;
        while (System.currentTimeMillis() < deadline) {
            healedInv = invoiceRepository.findById(dlqInv.getId()).orElseThrow();
            if (healedInv.getRecognizedTotal() != null) {
                break;
            }
            Thread.sleep(100L);
        }
        assertNotNull(healedInv);
        assertNotNull(healedInv.getRecognizedTotal(), "死信重放后应自动重新执行识票并填充票面金额");

        // 3. Redis Pub/Sub 跨实例 SSE UTF-8 反序列化与账号吊销即时断连闭环验证（防止默认 JdkSerializationRedisSerializer 导致消息静默丢失）
        Long testSseUid = 999_888L;
        sseNotificationHub.connect(testSseUid);
        Map<?, ?> emittersMap = (Map<?, ?>) ReflectionTestUtils.getField(sseNotificationHub, "emitters");
        assertNotNull(emittersMap);
        assertTrue(emittersMap.containsKey(testSseUid));
        sseNotificationHub.disconnectUser(testSseUid);
        long sseDeadline = System.currentTimeMillis() + 3_000L;
        while (System.currentTimeMillis() < sseDeadline && emittersMap.containsKey(testSseUid)) {
            Thread.sleep(50L);
        }
        assertFalse(emittersMap.containsKey(testSseUid), "通过 Redis Pub/Sub 广播吊销指令后必须成功反序列化并移除活跃 SseEmitter");
    }

    private String loginToken(String username, String password, String ip) throws Exception {
        String body = mockMvc.perform(post("/api/auth/login")
                        .header("X-Forwarded-For", ip)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return extractStr(body, "token");
    }

    private static String extractStr(String json, String field) {
        return json.replaceAll("(?s).*\"" + field + "\":\"([^\"]+)\".*", "$1");
    }
}

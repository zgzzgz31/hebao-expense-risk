package com.hebao;

import com.hebao.claim.ExpenseClaim;
import com.hebao.claim.ExpenseClaimRepository;
import com.hebao.common.DataMaskingUtil;
import com.hebao.risk.RiskEngine;
import com.hebao.risk.RiskLevel;
import com.hebao.user.AppUser;
import com.hebao.user.AppUserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class EnterpriseV4IntegrationTest {

    private static final byte[] PNG_BASE = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ExpenseClaimRepository claimRepository;

    @Autowired
    private AppUserRepository userRepository;

    @Autowired
    private StringRedisTemplate redis;

    @Test
    void dualTokenRefreshRotationAndLogoutRevocation() throws Exception {
        String loginBody = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"employee\",\"password\":\"Test123456\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.token").isNotEmpty())
                .andExpect(jsonPath("$.data.refreshToken").isNotEmpty())
                .andReturn().getResponse().getContentAsString();

        String token1 = extractJsonString(loginBody, "token");
        String refresh1 = extractJsonString(loginBody, "refreshToken");

        // Refresh rotates to new token pair
        String refreshBody = mockMvc.perform(post("/api/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + refresh1 + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.token").isNotEmpty())
                .andExpect(jsonPath("$.data.refreshToken").isNotEmpty())
                .andReturn().getResponse().getContentAsString();

        String token2 = extractJsonString(refreshBody, "token");
        String refresh2 = extractJsonString(refreshBody, "refreshToken");
        assertNotEquals(refresh1, refresh2);

        // Old refresh token is single-use and rejected on replay
        mockMvc.perform(post("/api/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + refresh1 + "\"}"))
                .andExpect(status().isUnauthorized());

        // Logout revokes both access token and refresh token
        mockMvc.perform(post("/api/auth/logout")
                        .header("Authorization", "Bearer " + token2)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + refresh2 + "\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + token2))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + refresh2 + "\"}"))
                .andExpect(status().isUnauthorized());

        // Cleanup token1
        mockMvc.perform(post("/api/auth/logout").header("Authorization", "Bearer " + token1))
                .andExpect(status().isOk());
    }

    @Test
    void dataMaskingMasksTaxNumbersCorrectly() {
        assertEquals("913100********001X", DataMaskingUtil.maskTaxNo("91310000MOCK00001X"));
        assertEquals("***", DataMaskingUtil.maskTaxNo("123456"));
        assertEquals("BANK****9876", DataMaskingUtil.maskBankRef("BANK202612129876"));
    }

    @Test
    void preRecognizePopulatesCacheAndReusesOnSecondCall() throws Exception {
        String empToken = token("employee");
        byte[] uniquePng = uniquePngBytes();

        String first = mockMvc.perform(multipart("/api/files/pre-recognize")
                        .file(new MockMultipartFile("file", "pre1.png", "image/png", uniquePng))
                        .header("Authorization", "Bearer " + empToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.fileId").isNumber())
                .andExpect(jsonPath("$.data.total").value(88.0))
                .andExpect(jsonPath("$.data.suggestedReason").isNotEmpty())
                .andExpect(jsonPath("$.data.cached").value(false))
                .andReturn().getResponse().getContentAsString();
        assertTrue(first.contains("\"suggestedExpenseTypeId\""));

        // Second upload with identical bytes hits Redis SHA-256 cache
        mockMvc.perform(multipart("/api/files/pre-recognize")
                        .file(new MockMultipartFile("file", "pre2.png", "image/png", uniquePng))
                        .header("Authorization", "Bearer " + empToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.cached").value(true))
                .andExpect(jsonPath("$.data.total").value(88.0));
    }

    @Test
    void walletFullLifecycleUploadUseCancelReleaseAndDelete() throws Exception {
        String empToken = token("employee");
        AppUser emp = userRepository.findByUsername("employee").orElseThrow();
        redis.delete("submit:debounce:" + emp.getId());

        byte[] uniquePng = uniquePngBytes();
        String uploaded = mockMvc.perform(multipart("/api/wallet/upload")
                        .file(new MockMultipartFile("file", "wallet-inv.png", "image/png", uniquePng))
                        .header("Authorization", "Bearer " + empToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("AVAILABLE"))
                .andExpect(jsonPath("$.data.total").value(88.0))
                .andReturn().getResponse().getContentAsString();

        Long walletId = Long.parseLong(extractJsonNumber(uploaded, "id"));
        Long fileId = Long.parseLong(extractJsonNumber(uploaded, "uploadedFileId"));

        // Duplicate upload into available wallet is blocked
        mockMvc.perform(multipart("/api/wallet/upload")
                        .file(new MockMultipartFile("file", "wallet-inv-dup.png", "image/png", uniquePng))
                        .header("Authorization", "Bearer " + empToken))
                .andExpect(status().isBadRequest());

        // Submit claim using wallet uploadedFileId
        String created = mockMvc.perform(post("/api/claims")
                        .header("Authorization", "Bearer " + empToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expenseTypeId":2,"reason":"使用电子票夹发票测试提交报销流程","claimAmount":88.00,"fileIds":[%d]}
                                """.formatted(fileId)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        Long claimId = Long.parseLong(extractJsonNumber(created, "id"));

        // Wallet item should now be USED
        mockMvc.perform(get("/api/wallet").param("status", "USED")
                        .header("Authorization", "Bearer " + empToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.id==" + walletId + ")].claimId").value(org.hamcrest.Matchers.hasItem(claimId.intValue())));

        // AI Copilot works on this claim
        mockMvc.perform(post("/api/claims/" + claimId + "/ai-copilot")
                        .header("Authorization", "Bearer " + empToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.recommendation").isNotEmpty())
                .andExpect(jsonPath("$.data.summary").isNotEmpty())
                .andExpect(jsonPath("$.data.suggestedComment").isNotEmpty());

        // Cancel claim -> wallet item automatically returns to AVAILABLE (if still RECOGNIZING or PENDING_FINANCE)
        ExpenseClaim c = claimRepository.findById(claimId).orElseThrow();
        if (ExpenseClaim.RECOGNIZING.equals(c.getStatus()) || ExpenseClaim.PENDING_FINANCE.equals(c.getStatus())) {
            mockMvc.perform(post("/api/claims/" + claimId + "/cancel")
                            .header("Authorization", "Bearer " + empToken))
                    .andExpect(status().isOk());

            mockMvc.perform(get("/api/wallet").param("status", "AVAILABLE")
                            .header("Authorization", "Bearer " + empToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data[?(@.id==" + walletId + ")].status").value(org.hamcrest.Matchers.hasItem("AVAILABLE")));

            // Delete available wallet item
            mockMvc.perform(delete("/api/wallet/" + walletId)
                            .header("Authorization", "Bearer " + empToken))
                    .andExpect(status().isOk());
        }
    }

    @Test
    void paymentBatchFailRetryAndExportCsv() throws Exception {
        AppUser emp = userRepository.findByUsername("employee").orElseThrow();
        ExpenseClaim claim = ExpenseClaim.create(
                "BXPAY" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(),
                emp.getId(),
                2L,
                "批量付款闭环测试报销单",
                new BigDecimal("128.50")
        );
        claim.moveTo(ExpenseClaim.PENDING_MANAGER, null);
        claim.moveTo(ExpenseClaim.APPROVED, null);
        claim = claimRepository.save(claim);

        String finToken = token("finance");

        // 1. Create batch with simulated bank timeout failure
        String failedBatch = mockMvc.perform(post("/api/finance/payments/batch")
                        .header("Authorization", "Bearer " + finToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"claimIds":[%d],"channel":"CORPORATE_BANK","remark":"失败重试测试","simulateFailure":true}
                                """.formatted(claim.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("FAILED"))
                .andReturn().getResponse().getContentAsString();
        Long batchId = Long.parseLong(extractJsonNumber(failedBatch, "id"));
        assertEquals(ExpenseClaim.APPROVED, claimRepository.findById(claim.getId()).orElseThrow().getStatus());

        // 2. Retry failed batch -> COMPLETED & claim PAID
        mockMvc.perform(post("/api/finance/payments/batches/" + batchId + "/retry")
                        .header("Authorization", "Bearer " + finToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bankRef\":\"BANK-RETRY-OK-001\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("COMPLETED"))
                .andExpect(jsonPath("$.data.bankRef").value("BANK-RETRY-OK-001"));

        ExpenseClaim paid = claimRepository.findById(claim.getId()).orElseThrow();
        assertEquals(ExpenseClaim.PAID, paid.getStatus());
        assertEquals(batchId, paid.getPaymentBatchId());

        // 3. Export bank disbursement CSV
        byte[] csvBytes = mockMvc.perform(get("/api/finance/payments/batches/" + batchId + "/export")
                        .header("Authorization", "Bearer " + finToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        String csv = new String(csvBytes, StandardCharsets.UTF_8);
        assertTrue(csv.contains(claim.getClaimNo()));
        assertTrue(csv.contains("BANK-RETRY-OK-001"));
    }

    @Test
    void dashboardAndRiskGraphEnforceRoleAccess() throws Exception {
        mockMvc.perform(get("/api/stats/dashboard").header("Authorization", "Bearer " + token("admin")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.monthlyTrend.length()", is(6)))
                .andExpect(jsonPath("$.data.riskGraph.nodes").isArray())
                .andExpect(jsonPath("$.data.totalClaims", greaterThanOrEqualTo(0)));

        mockMvc.perform(get("/api/stats/risk-graph").header("Authorization", "Bearer " + token("finance")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.links").isArray());

        mockMvc.perform(get("/api/stats/dashboard").header("Authorization", "Bearer " + token("employee")))
                .andExpect(status().isForbidden());
    }

    @Test
    void managerBatchApproveAndDetailExposesExpenseTypeId() throws Exception {
        AppUser emp = userRepository.findByUsername("employee").orElseThrow();
        AppUser mgr = userRepository.findByUsername("manager").orElseThrow();
        ExpenseClaim c1 = ExpenseClaim.create(
                "BXMGR" + UUID.randomUUID().toString().substring(0, 7).toUpperCase(),
                emp.getId(),
                2L,
                "主管批量审批测试单据一",
                new BigDecimal("66.00")
        );
        c1.moveTo(ExpenseClaim.PENDING_MANAGER, null);
        c1.assignApprover(mgr.getId(), 1);
        c1 = claimRepository.save(c1);

        String empToken = token("employee");
        mockMvc.perform(get("/api/claims/" + c1.getId()).header("Authorization", "Bearer " + empToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.expenseTypeId").value(2));

        String mgrToken = token("manager");
        mockMvc.perform(post("/api/approvals/batch-approve")
                        .header("Authorization", "Bearer " + mgrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"claimIds\":[" + c1.getId() + "]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.approvedCount").value(1));

        assertEquals(ExpenseClaim.APPROVED, claimRepository.findById(c1.getId()).orElseThrow().getStatus());
    }

    @Test
    void riskEngineEvaluatesR012R013R014Accurately() {
        RiskEngine engine = new RiskEngine();
        LocalDate saturday = LocalDate.of(2026, 12, 12);
        assertEquals(DayOfWeek.SATURDAY, saturday.getDayOfWeek());

        // R012 high tamper -> REJECT
        RiskEngine.InvoiceFact tampered = new RiskEngine.InvoiceFact(
                1L, "#1001", "1001", LocalDate.of(2026, 12, 10),
                "91310000S1", "星澜科技", new BigDecimal("88.00"),
                "sha1", "91310000B1", new BigDecimal("80.00"), new BigDecimal("8.00"),
                86, "疑似PS改字"
        );
        RiskEngine.Outcome r12 = engine.evaluate(new RiskEngine.Context(
                new BigDecimal("88.00"), new BigDecimal("200.00"), "星澜科技",
                new BigDecimal("0.20"), 3, 5, new BigDecimal("5000.00"),
                true, false, false, false, 1,
                List.of(tampered), List.of(), "91310000B1", 180, false, false,
                true, false, 0, BigDecimal.ZERO, false, "餐饮"
        ));
        assertEquals(RiskLevel.REJECT, r12.level());
        assertTrue(r12.hits().stream().anyMatch(h -> "R012".equals(h.code())));

        // R013 split claim -> MANUAL
        RiskEngine.InvoiceFact cleanInv = new RiskEngine.InvoiceFact(
                2L, "#1002", "1002", LocalDate.of(2026, 12, 10),
                "91310000S2", "星澜科技", new BigDecimal("180.00"),
                "sha2", "91310000B1", new BigDecimal("169.81"), new BigDecimal("10.19"),
                0, null
        );
        RiskEngine.Outcome r13 = engine.evaluate(new RiskEngine.Context(
                new BigDecimal("180.00"), new BigDecimal("200.00"), "星澜科技",
                new BigDecimal("0.20"), 3, 5, new BigDecimal("5000.00"),
                true, false, false, false, 2,
                List.of(cleanInv), List.of(), "91310000B1", 180, false, false,
                true, true, 1, new BigDecimal("180.00"), false, "餐饮"
        ));
        assertEquals(RiskLevel.MANUAL, r13.level());
        assertTrue(r13.hits().stream().anyMatch(h -> "R013".equals(h.code())));

        // R014 weekend office purchase -> MANUAL, while small weekend overtime meal -> PASS
        RiskEngine.InvoiceFact satInv = new RiskEngine.InvoiceFact(
                3L, "#1003", "1003", saturday,
                "91310000S3", "星澜科技", new BigDecimal("88.00"),
                "sha3", "91310000B1", new BigDecimal("80.00"), new BigDecimal("8.00"),
                0, null
        );
        RiskEngine.Outcome r14Office = engine.evaluate(new RiskEngine.Context(
                new BigDecimal("88.00"), new BigDecimal("500.00"), "星澜科技",
                new BigDecimal("0.20"), 3, 5, new BigDecimal("5000.00"),
                true, false, false, false, 1,
                List.of(satInv), List.of(), "91310000B1", 180, false, false,
                true, false, 0, BigDecimal.ZERO, true, "办公"
        ));
        assertEquals(RiskLevel.MANUAL, r14Office.level());
        assertTrue(r14Office.hits().stream().anyMatch(h -> "R014".equals(h.code())));

        RiskEngine.Outcome r14SmallMeal = engine.evaluate(new RiskEngine.Context(
                new BigDecimal("88.00"), new BigDecimal("200.00"), "星澜科技",
                new BigDecimal("0.20"), 3, 5, new BigDecimal("5000.00"),
                true, false, false, false, 1,
                List.of(satInv), List.of(), "91310000B1", 180, false, false,
                true, false, 0, BigDecimal.ZERO, true, "餐饮"
        ));
        assertEquals(RiskLevel.PASS, r14SmallMeal.level());
        assertFalse(r14SmallMeal.hits().stream().anyMatch(h -> "R014".equals(h.code())));
    }

    private String token(String username) throws Exception {
        String body = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"password\":\"Test123456\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return extractJsonString(body, "token");
    }

    private static byte[] uniquePngBytes() {
        byte[] suffix = UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8);
        byte[] out = Arrays.copyOf(PNG_BASE, PNG_BASE.length + suffix.length);
        System.arraycopy(suffix, 0, out, PNG_BASE.length, suffix.length);
        return out;
    }

    private static String extractJsonString(String json, String field) {
        return json.replaceAll("(?s).*\"" + field + "\":\"([^\"]+)\".*", "$1");
    }

    private static String extractJsonNumber(String json, String field) {
        return json.replaceAll("(?s).*\"" + field + "\":(\\d+).*", "$1");
    }
}

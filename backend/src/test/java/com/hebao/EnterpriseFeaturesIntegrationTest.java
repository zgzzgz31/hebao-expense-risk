package com.hebao;

import com.hebao.claim.ExpenseClaim;
import com.hebao.file.ArchiveVoucherService;
import com.hebao.notify.Notice;
import com.hebao.notify.NotificationRepository;
import com.hebao.user.AppUser;
import com.hebao.user.AppUserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.Base64;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureObservability
class EnterpriseFeaturesIntegrationTest {

    private static final byte[] PNG = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AppUserRepository appUserRepository;

    @Autowired
    private NotificationRepository notificationRepository;

    @Autowired
    private ArchiveVoucherService archiveVoucherService;

    @Autowired
    private StringRedisTemplate redis;

    @Test
    void adminRuleUpdatePersistsAndWritesAuditLog() throws Exception {
        String adminToken = token("admin");
        try {
            mockMvc.perform(put("/api/settings/rules/R008")
                            .header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"largeAmount\":6000.00,\"enabled\":true}"))
                    .andExpect(status().isOk())
                    .andExpect(header().exists("X-Trace-Id"))
                    .andExpect(jsonPath("$.traceId").isNotEmpty());

            mockMvc.perform(get("/api/settings/rules")
                            .header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data[?(@.ruleCode=='R008')].largeAmount").value(org.hamcrest.Matchers.hasItem(6000.0)));

            mockMvc.perform(get("/api/admin/audit-logs")
                            .header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.total").value(greaterThanOrEqualTo(1)));
        } finally {
            mockMvc.perform(put("/api/settings/rules/R008")
                            .header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"largeAmount\":5000.00,\"enabled\":true}"))
                    .andExpect(status().isOk());
        }
    }

    @Test
    void notificationMarkReadPersistsInDatabase() throws Exception {
        AppUser employee = appUserRepository.findByUsername("employee").orElseThrow();
        Notice created = notificationRepository.save(Notice.create(employee.getId(), null, "集成测试通知"));
        String empToken = token("employee");
        try {
            mockMvc.perform(post("/api/notifications/" + created.getId() + "/read")
                            .header("Authorization", "Bearer " + empToken))
                    .andExpect(status().isOk());

            mockMvc.perform(get("/api/notifications")
                            .header("Authorization", "Bearer " + empToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data[?(@.id==" + created.getId() + ")].read").value(org.hamcrest.Matchers.hasItem(true)));
        } finally {
            notificationRepository.deleteById(created.getId());
        }
    }

    @Test
    void logoutBlacklistsJwtImmediately() throws Exception {
        String empToken = token("employee");
        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + empToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.username").value("employee"));

        mockMvc.perform(post("/api/auth/logout").header("Authorization", "Bearer " + empToken))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + empToken))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsSpoofedMagicBytesUpload() throws Exception {
        String empToken = token("employee");
        mockMvc.perform(multipart("/api/files")
                        .file(new MockMultipartFile("file", "fake.png", "image/png", "not-a-real-png-payload".getBytes()))
                        .header("Authorization", "Bearer " + empToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("文件内容与声明类型不匹配")));
    }

    @Test
    void systemInfoPaginationAndMqStatusWork() throws Exception {
        mockMvc.perform(get("/api/system/info"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.recognitionMode").isNotEmpty());

        String empToken = token("employee");
        mockMvc.perform(get("/api/claims/page?page=0&size=5").header("Authorization", "Bearer " + empToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items").isArray());

        String adminToken = token("admin");
        mockMvc.perform(get("/api/admin/mq-status").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.name=='q.recognize.dlq')]").isNotEmpty());
    }

    @Test
    void v3SpelDryRunApprovalFlowsOutboxDlqPrometheusAndVoucherWork() throws Exception {
        String adminToken = token("admin");

        mockMvc.perform(post("/api/admin/custom-rules/test")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expression":"#claimAmount >= 500 && #reason.contains('出差')","claimAmount":600,"reason":"北京出差住宿"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.matched").value(true));

        mockMvc.perform(get("/api/admin/approval-flows").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(greaterThanOrEqualTo(3)));

        mockMvc.perform(get("/api/admin/outbox").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isArray());

        mockMvc.perform(get("/api/admin/mq/dlq").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isArray());

        mockMvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("hebao_outbox_pending_count")));

        mockMvc.perform(post("/api/admin/custom-rules/ai-generate")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"prompt\":\"办公类目超过800元且多张发票转人工\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.expression").isNotEmpty());

        mockMvc.perform(post("/api/admin/ai-report")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.report").isNotEmpty());

        AppUser employee = appUserRepository.findByUsername("employee").orElseThrow();
        ExpenseClaim synthetic = ExpenseClaim.create("BXTEST001", employee.getId(), 1L, "测试凭证生成", new BigDecimal("88.00"));
        byte[] pdf = archiveVoucherService.generatePdfBytes(synthetic);
        assertTrue(pdf.length > 100);
        assertEquals('%', (char) pdf[0]);
        assertEquals('P', (char) pdf[1]);
        assertEquals('D', (char) pdf[2]);
        assertEquals('F', (char) pdf[3]);
    }

    @Test
    void multiItemClaimCreatesOutboxAndFreezesThenReleasesBudgetOnCancel() throws Exception {
        AppUser employee = appUserRepository.findByUsername("employee").orElseThrow();
        redis.delete("submit:debounce:" + employee.getId());
        String empToken = token("employee");
        byte[] uniquePng = new byte[PNG.length + 8];
        System.arraycopy(PNG, 0, uniquePng, 0, PNG.length);
        byte[] nonce = String.valueOf(System.nanoTime()).getBytes();
        System.arraycopy(nonce, 0, uniquePng, PNG.length, Math.min(8, nonce.length));
        String fileBody = mockMvc.perform(multipart("/api/files")
                        .file(new MockMultipartFile("file", "inv.png", "image/png", uniquePng))
                        .header("Authorization", "Bearer " + empToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String fileId = fileBody.replaceAll("(?s).*\"id\":(\\d+).*", "$1");

        String created = mockMvc.perform(post("/api/claims")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + empToken)
                        .content("""
                                {
                                  "expenseTypeId": 2,
                                  "reason": "上海出差交通与加班餐饮费用明细转人工核验",
                                  "claimAmount": 230.00,
                                  "fileIds": [%s],
                                  "items": [
                                    {"expenseTypeId": 1, "amount": 120.00, "description": "市内交通"},
                                    {"expenseTypeId": 2, "amount": 110.00, "description": "加班简餐"}
                                  ]
                                }
                                """.formatted(fileId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").isNumber())
                .andReturn().getResponse().getContentAsString();
        String claimId = created.replaceAll("(?s).*\"id\":(\\d+).*", "$1");

        mockMvc.perform(get("/api/claims/" + claimId).header("Authorization", "Bearer " + empToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(2));

        mockMvc.perform(post("/api/claims/" + claimId + "/cancel").header("Authorization", "Bearer " + empToken))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/claims/" + claimId).header("Authorization", "Bearer " + empToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CANCELLED"))
                .andExpect(jsonPath("$.data.budgetState").value("RELEASED"));
    }

    private String token(String username) throws Exception {
        String body = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"password\":\"Test123456\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return body.replaceAll("(?s).*\"token\":\"([^\"]+)\".*", "$1");
    }
}

package com.hebao;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Base64;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class ClaimSubmitIntegrationTest {

    private static final byte[] PNG = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private RabbitAdmin rabbitAdmin;

    @Test
    void employeeSubmitsClaimAndVisibilityFollowsManagerLine() throws Exception {
        String employee = token("employee");
        String fileBody = mockMvc.perform(multipart("/api/files")
                        .file(new MockMultipartFile("file", "invoice.png", "image/png", PNG))
                        .header("Authorization", "Bearer " + employee))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").isNumber())
                .andReturn().getResponse().getContentAsString();
        String fileId = fileBody.replaceAll("(?s).*\"id\":(\\d+).*", "$1");

        String created = mockMvc.perform(post("/api/claims")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + employee)
                        .content("""
                                {"expenseTypeId":2,"reason":"项目组加班晚餐报销费","claimAmount":88.00,"fileIds":[%s]}
                                """.formatted(fileId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("RECOGNIZING"))
                .andExpect(jsonPath("$.data.claimNo").value(containsString("BX")))
                .andReturn().getResponse().getContentAsString();
        String claimNo = created.replaceAll("(?s).*\"claimNo\":\"([^\"]+)\".*", "$1");
        String claimId = created.replaceAll("(?s).*\"id\":(\\d+).*", "$1");

        mockMvc.perform(get("/api/claims").header("Authorization", "Bearer " + employee))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].claimNo", hasItem(claimNo)));
        mockMvc.perform(get("/api/claims").header("Authorization", "Bearer " + token("manager")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].claimNo", hasItem(claimNo)));
        mockMvc.perform(get("/api/claims").header("Authorization", "Bearer " + token("director")))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString(claimNo))));
        mockMvc.perform(get("/api/claims").header("Authorization", "Bearer " + token("finance")))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString(claimNo))));
        mockMvc.perform(get("/api/claims/" + claimId).header("Authorization", "Bearer " + token("director")))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/claims")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + employee)
                        .content("""
                                {"expenseTypeId":2,"reason":"项目组加班晚餐报销费","claimAmount":88.00,"fileIds":[%s]}
                                """.formatted(fileId)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("请勿频繁提交"));

        mockMvc.perform(post("/api/claims")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + token("director"))
                        .content("""
                                {"expenseTypeId":2,"reason":"项目组加班晚餐报销费","claimAmount":88.00,"fileIds":[1]}
                                """))
                .andExpect(status().isForbidden());

        Number queued = (Number) rabbitAdmin.getQueueProperties("q.recognize.delay").get(RabbitAdmin.QUEUE_MESSAGE_COUNT);
        assertTrue(queued.intValue() >= 1);
    }

    @Test
    void rejectsUnsupportedFileType() throws Exception {
        mockMvc.perform(multipart("/api/files")
                        .file(new MockMultipartFile("file", "note.txt", "text/plain", "hello".getBytes()))
                        .header("Authorization", "Bearer " + token("employee")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", not(containsString("10MB"))));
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

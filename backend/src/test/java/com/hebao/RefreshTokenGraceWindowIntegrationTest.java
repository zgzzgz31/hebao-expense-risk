package com.hebao;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "hebao.jwt.refresh-grace-seconds=8")
class RefreshTokenGraceWindowIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void refreshGraceWindowReturnsIdenticalRotatedPairForConcurrentTabsAndHonorsLogout() throws Exception {
        String loginBody = mockMvc.perform(post("/api/auth/login")
                        .header("X-Forwarded-For", "10.30.0.1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"employee\",\"password\":\"Test123456\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        String refresh1 = extractStr(loginBody, "refreshToken");

        // Tab A 首次刷新成功轮换
        String tabARes = mockMvc.perform(post("/api/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + refresh1 + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String token2 = extractStr(tabARes, "token");
        String refresh2 = extractStr(tabARes, "refreshToken");
        assertNotEquals(refresh1, refresh2);

        // Tab B 在 8s 宽限窗口内使用旧 refresh1 并发刷新 -> 幂等返回与 Tab A 相同的 token2/refresh2，不踢掉会话
        String tabBRes = mockMvc.perform(post("/api/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + refresh1 + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertEquals(token2, extractStr(tabBRes, "token"));
        assertEquals(refresh2, extractStr(tabBRes, "refreshToken"));

        // 登出注销 refresh2 后，宽限窗口内的旧 refresh1 也立即失效返回 401
        mockMvc.perform(post("/api/auth/logout")
                        .header("Authorization", "Bearer " + token2)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + refresh2 + "\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + refresh1 + "\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void trueSimultaneousMultiTabRefreshDoesNotRaceInto401() throws Exception {
        for (int round = 0; round < 5; round++) {
            String loginBody = mockMvc.perform(post("/api/auth/login")
                            .header("X-Forwarded-For", "10.30.1." + (round + 1))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"username\":\"employee\",\"password\":\"Test123456\"}"))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            String rt1 = extractStr(loginBody, "refreshToken");

            java.util.concurrent.CountDownLatch ready = new java.util.concurrent.CountDownLatch(2);
            java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
            try (java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
                var f1 = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                    ready.countDown();
                    try {
                        go.await();
                        return mockMvc.perform(post("/api/auth/refresh")
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content("{\"refreshToken\":\"" + rt1 + "\"}"))
                                .andReturn().getResponse();
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                }, pool);
                var f2 = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                    ready.countDown();
                    try {
                        go.await();
                        return mockMvc.perform(post("/api/auth/refresh")
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content("{\"refreshToken\":\"" + rt1 + "\"}"))
                                .andReturn().getResponse();
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                }, pool);
                ready.await(5, java.util.concurrent.TimeUnit.SECONDS);
                go.countDown();
                var r1 = f1.get(10, java.util.concurrent.TimeUnit.SECONDS);
                var r2 = f2.get(10, java.util.concurrent.TimeUnit.SECONDS);
                assertEquals(200, r1.getStatus(), "Tab A simultaneous refresh must succeed (round " + round + ")");
                assertEquals(200, r2.getStatus(), "Tab B simultaneous refresh must succeed via in-flight grace wait (round " + round + ")");
                assertEquals(extractStr(r1.getContentAsString(), "token"), extractStr(r2.getContentAsString(), "token"));
                assertEquals(extractStr(r1.getContentAsString(), "refreshToken"), extractStr(r2.getContentAsString(), "refreshToken"));
            }
        }
    }

    private static String extractStr(String json, String field) {
        return json.replaceAll("(?s).*\"" + field + "\":\"([^\"]+)\".*", "$1");
    }
}

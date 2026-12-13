package com.hebao;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;

/**
 * 测试环境自动隔离初始化：优先通过 RabbitMQ Management API 自动创建 /hebao_test 虚拟主机，
 * 若当前环境未开启 15672 管理端口则平滑回退至默认 / 虚拟主机。
 */
public class TestRabbitVhostInitializer implements EnvironmentPostProcessor {

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (!Arrays.asList(environment.getActiveProfiles()).contains("test")) {
            return;
        }
        String vhost = environment.getProperty("spring.rabbitmq.virtual-host", "/");
        if ("/".equals(vhost) || vhost.isBlank()) {
            return;
        }
        String host = environment.getProperty("spring.rabbitmq.host", "localhost");
        String user = environment.getProperty("spring.rabbitmq.username", "guest");
        String pass = environment.getProperty("spring.rabbitmq.password", "guest");
        String mgmtPort = environment.getProperty("TEST_RABBIT_MGMT_PORT", "15672");
        if (!ensureVhostViaManagementApi(host, mgmtPort, user, pass, vhost)) {
            environment.getPropertySources().addFirst(
                    new MapPropertySource("testRabbitFallback", Map.of("spring.rabbitmq.virtual-host", "/"))
            );
        }
    }

    private static boolean ensureVhostViaManagementApi(
            String host,
            String mgmtPort,
            String user,
            String pass,
            String vhost
    ) {
        try {
            String encodedVhost = java.net.URLEncoder.encode(vhost, StandardCharsets.UTF_8);
            String basicAuth = "Basic " + Base64.getEncoder()
                    .encodeToString((user + ":" + pass).getBytes(StandardCharsets.UTF_8));

            int vhostCode = putJson(
                    "http://" + host + ":" + mgmtPort + "/api/vhosts/" + encodedVhost,
                    basicAuth,
                    "{}"
            );
            if (vhostCode < 200 || vhostCode >= 300) {
                return false;
            }
            String encodedUser = java.net.URLEncoder.encode(user, StandardCharsets.UTF_8);
            int permCode = putJson(
                    "http://" + host + ":" + mgmtPort + "/api/permissions/" + encodedVhost + "/" + encodedUser,
                    basicAuth,
                    "{\"configure\":\".*\",\"write\":\".*\",\"read\":\".*\"}"
            );
            return permCode >= 200 && permCode < 300;
        } catch (Exception ignored) {
            return false;
        }
    }

    private static int putJson(String url, String auth, String body) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) URI.create(url).toURL().openConnection();
        conn.setConnectTimeout(1500);
        conn.setReadTimeout(2000);
        conn.setRequestMethod("PUT");
        conn.setDoOutput(true);
        conn.setRequestProperty("Authorization", auth);
        conn.setRequestProperty("Content-Type", "application/json");
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        conn.getOutputStream().write(bytes);
        int code = conn.getResponseCode();
        conn.disconnect();
        return code;
    }
}

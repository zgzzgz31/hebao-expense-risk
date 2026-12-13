package com.hebao.risk;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hebao.recognition.RecognitionProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * R011 AI 语义合规审查：核查报销类目、事由与发票销方行业语义一致性（禁用无效推理 CoT 并裁剪落库长度）。
 */
@Service
public class SemanticComplianceAnalyzer {

    private static final Logger log = LoggerFactory.getLogger(SemanticComplianceAnalyzer.class);
    private static final List<String> SENSITIVE_WORDS = List.of(
            "烟酒", "名酒", "茅台", "五粮液", "礼品卡", "购物卡", "预付卡",
            "KTV", "夜总会", "洗浴", "足浴", "会所", "珠宝", "奢侈品", "私人旅游"
    );

    private final RecognitionProperties properties;
    private final RestClient restClient;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public SemanticComplianceAnalyzer(RecognitionProperties properties) {
        this.properties = properties;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(10));
        factory.setReadTimeout(Duration.ofSeconds(30));
        this.restClient = RestClient.builder()
                .baseUrl(properties.baseUrl())
                .requestFactory(factory)
                .build();
    }

    public SemanticResult analyze(String expenseTypeName, String reason, List<String> sellerNames, BigDecimal claimAmount) {
        SemanticResult local = analyzeLocally(expenseTypeName, reason, sellerNames);
        if (!local.compliant() || !properties.live()) {
            return local;
        }
        try {
            String prompt = """
                    你是企业财务风控审核助手。请判断以下报销是否合规，仅返回 JSON：
                    {"compliant": true/false, "reason": "简短中文说明（不超过60字）"}
                    费用类型：%s
                    报销金额：%s
                    报销事由：%s
                    发票销方：%s
                    """.formatted(expenseTypeName, claimAmount, reason, String.join("、", sellerNames));
            Map<String, Object> body = buildRequestBody(prompt);
            String raw = restClient.post()
                    .uri("/chat/completions")
                    .header("Authorization", "Bearer " + properties.apiKey())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);
            JsonNode root = objectMapper.readTree(raw);
            JsonNode msgNode = root.path("choices").path(0).path("message");
            String content = msgNode.path("content").asText("");
            if (content.isBlank()) {
                content = msgNode.path("reasoning_content").asText("");
            }
            int start = content.indexOf('{');
            int end = content.lastIndexOf('}');
            if (start >= 0 && end > start) {
                JsonNode parsed = objectMapper.readTree(content.substring(start, end + 1));
                boolean compliant = parsed.path("compliant").asBoolean(true);
                String msg = truncate(parsed.path("reason").asText("语义审查通过").trim(), 240);
                return new SemanticResult(compliant, msg);
            }
        } catch (Exception exception) {
            log.debug("AI 语义审查降级为本地规则: {}", exception.getMessage());
        }
        return local;
    }

    Map<String, Object> buildRequestBody(String prompt) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", properties.model());
        body.put("temperature", 0.1);
        body.put("max_tokens", 512);
        String model = properties.model() == null ? "" : properties.model().toLowerCase(Locale.ROOT);
        String baseUrl = properties.baseUrl() == null ? "" : properties.baseUrl().toLowerCase(Locale.ROOT);
        if (model.contains("deepseek") || baseUrl.contains("deepseek")) {
            body.put("thinking", Map.of("type", "disabled"));
        }
        body.put("messages", List.of(Map.of("role", "user", "content", prompt)));
        return body;
    }

    public SemanticResult analyzeLocally(String expenseTypeName, String reason, List<String> sellerNames) {
        String combined = (reason == null ? "" : reason) + " " + String.join(" ", sellerNames == null ? List.of() : sellerNames);
        String upper = combined.toUpperCase();
        for (String word : SENSITIVE_WORDS) {
            if (upper.contains(word.toUpperCase())) {
                return new SemanticResult(false, "AI 语义合规预警：检测到敏感消费关键词「" + word + "」");
            }
        }
        String typeStr = expenseTypeName == null ? "" : expenseTypeName;
        if ("交通".equals(typeStr) && containsAny(combined, "餐馆", "火锅", "酒店住宿", "白酒")) {
            return new SemanticResult(false, "AI 语义合规预警：交通类目与事由/销方行业明显不匹配");
        }
        if ("办公".equals(typeStr) && containsAny(combined, "旅游", "景点门票", "火锅", "烧烤")) {
            return new SemanticResult(false, "AI 语义合规预警：办公类目与事由/销方行业明显不匹配");
        }
        return new SemanticResult(true, "语义合规校验通过：报销事由与发票销方一致");
    }

    private static boolean containsAny(String text, String... keywords) {
        for (String kw : keywords) {
            if (text.contains(kw)) {
                return true;
            }
        }
        return false;
    }

    private static String truncate(String value, int maxLen) {
        if (value == null) {
            return null;
        }
        return value.length() > maxLen ? value.substring(0, maxLen) : value;
    }

    public record SemanticResult(boolean compliant, String summary) {
    }
}

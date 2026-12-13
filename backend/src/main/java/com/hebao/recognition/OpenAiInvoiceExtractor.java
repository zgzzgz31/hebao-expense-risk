package com.hebao.recognition;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class OpenAiInvoiceExtractor implements InvoiceExtractor {

    private static final Logger log = LoggerFactory.getLogger(OpenAiInvoiceExtractor.class);
    private static final Pattern DATE_CN = Pattern.compile("(\\d{4})\\s*[年\\-/\\.]\\s*(\\d{1,2})\\s*[月\\-/\\.]\\s*(\\d{1,2})\\s*日?");

    private final RecognitionProperties properties;
    private final RestClient restClient;
    private final PdfDigitalInvoiceParser pdfParser;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public OpenAiInvoiceExtractor(
            RecognitionProperties properties,
            RestClient.Builder builder,
            PdfDigitalInvoiceParser pdfParser
    ) {
        this.properties = properties;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(10));
        factory.setReadTimeout(Duration.ofSeconds(60));
        this.restClient = builder
                .baseUrl(properties.baseUrl())
                .requestFactory(factory)
                .build();
        this.pdfParser = pdfParser;
    }

    @Override
    public InvoiceExtraction extract(byte[] fileBytes, String contentType) {
        byte[] imageBytes = fileBytes;
        String effectiveType = contentType;
        if ("application/pdf".equalsIgnoreCase(contentType)) {
            imageBytes = pdfParser.renderFirstPageToPng(fileBytes);
            effectiveType = "image/png";
        }
        String dataUrl = "data:" + effectiveType + ";base64," + Base64.getEncoder().encodeToString(imageBytes);
        String prompt = """
                你是企业财务票据识别与视觉防伪审计引擎。请仔细识别图片中的中国增值税发票、数电票、电子客票或行程单，只返回严格 JSON（不要 Markdown 代码块或额外解释）。
                字段固定为：
                invoiceCode, invoiceNumber, invoiceDate, sellerName, sellerTaxNo, buyerName, buyerTaxNo, amount, tax, total, tamperRiskScore, tamperNotes
                要求：
                1. invoiceDate 格式统一为 yyyy-MM-dd；
                2. amount（不含税金额）、tax（税额）、total（价税合计）只返回纯数字，如 88.00；
                3. tamperRiskScore 为 0~100 整数：0 表示正常清晰原件，30~59 表示轻度翻拍反光或局部模糊，60~100 表示存在明显 PS 改字痕迹、字体不一致、金额区域涂改、手写无章或明显非真实发票；
                4. tamperNotes 简述视觉异常原因（正常时返回 null）；
                5. 图片不是发票或字段不可见时对应字段返回 null，严禁编造数据。
                """;
        Map<String, Object> body = buildRequestBody(prompt, dataUrl);
        String raw;
        try {
            raw = restClient.post()
                    .uri("/chat/completions")
                    .header("Authorization", "Bearer " + properties.apiKey())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .onStatus(status -> status.value() == 429 || status.is5xxServerError(), (request, response) -> {
                        throw new RecognitionException("识票服务限流或暂不可用 HTTP " + response.getStatusCode().value(), true, null);
                    })
                    .onStatus(status -> status.is4xxClientError(), (request, response) -> {
                        String errBody = "";
                        try {
                            errBody = new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8);
                        } catch (Exception ignored) {
                        }
                        log.warn("识票接口返回 4xx status={} body={}", response.getStatusCode().value(),
                                errBody.length() > 300 ? errBody.substring(0, 300) : errBody);
                        throw new RecognitionException("识票请求被拒绝 HTTP " + response.getStatusCode().value(), false, null);
                    })
                    .body(String.class);
        } catch (RecognitionException exception) {
            throw exception;
        } catch (RestClientException exception) {
            throw new RecognitionException("识票请求失败: " + exception.getMessage(), true, exception);
        }
        return parse(raw);
    }

    Map<String, Object> buildRequestBody(String prompt, String dataUrl) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", properties.model());
        body.put("temperature", 0.1);
        body.put("max_tokens", 1024);
        if (isDeepSeekModel()) {
            // 关闭推理型 VLM 默认思维链（CoT），消除 95%+ 无效 reasoning_tokens 消耗与 length 截断风险
            body.put("thinking", Map.of("type", "disabled"));
        }
        body.put("messages", List.of(Map.of(
                "role", "user",
                "content", List.of(
                        Map.of("type", "text", "text", prompt),
                        Map.of("type", "image_url", "image_url", Map.of("url", dataUrl))
                )
        )));
        return body;
    }

    private boolean isDeepSeekModel() {
        String model = properties.model() == null ? "" : properties.model().toLowerCase(Locale.ROOT);
        String baseUrl = properties.baseUrl() == null ? "" : properties.baseUrl().toLowerCase(Locale.ROOT);
        return model.contains("deepseek") || baseUrl.contains("deepseek");
    }

    public InvoiceExtraction parse(String raw) {
        try {
            JsonNode root = objectMapper.readTree(raw);
            JsonNode msgNode = root.path("choices").path(0).path("message");
            String content = msgNode.path("content").asText("");
            if (content.isBlank()) {
                content = msgNode.path("reasoning_content").asText("");
            }
            String json = content.trim();
            int start = json.indexOf('{');
            int end = json.lastIndexOf('}');
            if (start < 0 || end <= start) {
                throw new RecognitionException("识票结果未返回 JSON 内容", false, null);
            }
            json = json.substring(start, end + 1);
            JsonNode fields = objectMapper.readTree(json);
            int tamperScore = Math.max(0, Math.min(100, fields.path("tamperRiskScore").asInt(0)));
            String tamperNotes = truncate(text(fields, "tamperNotes"), 240);
            return new InvoiceExtraction(
                    truncate(text(fields, "invoiceCode"), 32),
                    truncate(text(fields, "invoiceNumber"), 32),
                    parseDate(text(fields, "invoiceDate")),
                    truncate(text(fields, "sellerName"), 128),
                    truncate(text(fields, "sellerTaxNo"), 32),
                    truncate(text(fields, "buyerName"), 128),
                    truncate(text(fields, "buyerTaxNo"), 32),
                    parseMoney(text(fields, "amount")),
                    parseMoney(text(fields, "tax")),
                    parseMoney(text(fields, "total")),
                    raw,
                    tamperScore,
                    tamperNotes
            );
        } catch (RecognitionException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new RecognitionException("识票结果无法解析", false, exception);
        }
    }

    private static String truncate(String value, int maxLen) {
        if (value == null) {
            return null;
        }
        return value.length() > maxLen ? value.substring(0, maxLen) : value;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        String text = value.asText().trim();
        if (text.isEmpty() || "null".equalsIgnoreCase(text) || "none".equalsIgnoreCase(text)) {
            return null;
        }
        return text;
    }

    static LocalDate parseDate(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        try {
            return LocalDate.parse(trimmed, DateTimeFormatter.ISO_LOCAL_DATE);
        } catch (Exception ignored) {
        }
        Matcher matcher = DATE_CN.matcher(trimmed);
        if (matcher.find()) {
            try {
                return LocalDate.of(
                        Integer.parseInt(matcher.group(1)),
                        Integer.parseInt(matcher.group(2)),
                        Integer.parseInt(matcher.group(3))
                );
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    static BigDecimal parseMoney(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String cleaned = value
                .replace("¥", "")
                .replace("￥", "")
                .replace(",", "")
                .replace("元", "")
                .replace("RMB", "")
                .replace("CNY", "")
                .replaceAll("\\s+", "")
                .trim();
        if (cleaned.isEmpty()) {
            return null;
        }
        try {
            return new BigDecimal(cleaned);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}

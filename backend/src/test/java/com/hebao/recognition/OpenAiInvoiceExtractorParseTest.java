package com.hebao.recognition;

import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class OpenAiInvoiceExtractorParseTest {

    @Test
    void parsesMarkdownFencedJsonWithChineseDateAndCurrencySymbols() {
        OpenAiInvoiceExtractor extractor = new OpenAiInvoiceExtractor(
                new RecognitionProperties("test-key", "https://api.deepseek.com/v1", "deepseek-flash"),
                RestClient.builder(),
                new PdfDigitalInvoiceParser()
        );
        String raw = """
                {
                  "choices": [{
                    "message": {
                      "content": "```json\\n{\\"invoiceCode\\":null,\\"invoiceNumber\\":\\"26310000123456789012\\",\\"invoiceDate\\":\\"2026年12月10日\\",\\"sellerName\\":\\"上海示例餐厅\\",\\"sellerTaxNo\\":\\"91310000MOCK00002X\\",\\"buyerName\\":\\"星澜科技\\",\\"buyerTaxNo\\":\\"91310000MOCK00001X\\",\\"amount\\":\\"￥1,132.08\\",\\"tax\\":\\"67.92元\\",\\"total\\":\\"¥ 1,200.00\\"}\\n```"
                    }
                  }]
                }
                """;
        InvoiceExtraction parsed = extractor.parse(raw);
        assertNull(parsed.invoiceCode());
        assertEquals("26310000123456789012", parsed.invoiceNumber());
        assertEquals(LocalDate.of(2026, 12, 10), parsed.invoiceDate());
        assertEquals("星澜科技", parsed.buyerName());
        assertEquals(new BigDecimal("1132.08"), parsed.amount());
        assertEquals(new BigDecimal("67.92"), parsed.tax());
        assertEquals(new BigDecimal("1200.00"), parsed.total());
    }

    @Test
    void degradesBadDateAndMoneyToNullInsteadOfCrashing() {
        assertNull(OpenAiInvoiceExtractor.parseDate("无法识别"));
        assertNull(OpenAiInvoiceExtractor.parseMoney("N/A"));
    }

    @Test
    void parsesVisualTamperRiskFields() {
        OpenAiInvoiceExtractor extractor = new OpenAiInvoiceExtractor(
                new RecognitionProperties("test-key", "https://api.deepseek.com/v1", "deepseek-flash"),
                RestClient.builder(),
                new PdfDigitalInvoiceParser()
        );
        String raw = """
                {
                  "choices": [{
                    "message": {
                      "content": "{\\"invoiceNumber\\":\\"99887766\\",\\"total\\":88.00,\\"tamperRiskScore\\":85,\\"tamperNotes\\":\\"金额数字字体不一致，疑似PS篡改\\"}"
                    }
                  }]
                }
                """;
        InvoiceExtraction parsed = extractor.parse(raw);
        assertEquals(85, parsed.tamperRiskScore());
        assertEquals("金额数字字体不一致，疑似PS篡改", parsed.tamperNotes());
    }

    @Test
    void disablesDeepSeekThinkingCoTAndTruncatesOversizedModelFields() {
        OpenAiInvoiceExtractor deepSeekExtractor = new OpenAiInvoiceExtractor(
                new RecognitionProperties("test-key", "https://api.deepseek.com/v1", "deepseek-flash"),
                RestClient.builder(),
                new PdfDigitalInvoiceParser()
        );
        var dsBody = deepSeekExtractor.buildRequestBody("prompt", "data:image/png;base64,AA==");
        assertEquals(java.util.Map.of("type", "disabled"), dsBody.get("thinking"));

        OpenAiInvoiceExtractor openAiExtractor = new OpenAiInvoiceExtractor(
                new RecognitionProperties("test-key", "https://api.openai.com/v1", "gpt-4o-mini"),
                RestClient.builder(),
                new PdfDigitalInvoiceParser()
        );
        var oaBody = openAiExtractor.buildRequestBody("prompt", "data:image/png;base64,AA==");
        assertNull(oaBody.get("thinking"));

        String hugeNumber = "9".repeat(80);
        String hugeSeller = "超长商户名称".repeat(40);
        String raw = """
                {
                  "choices": [{
                    "message": {
                      "content": "{\\"invoiceNumber\\":\\"%s\\",\\"sellerName\\":\\"%s\\",\\"total\\":88.00}"
                    }
                  }]
                }
                """.formatted(hugeNumber, hugeSeller);
        InvoiceExtraction parsed = deepSeekExtractor.parse(raw);
        assertEquals(32, parsed.invoiceNumber().length());
        assertEquals(128, parsed.sellerName().length());
    }
}

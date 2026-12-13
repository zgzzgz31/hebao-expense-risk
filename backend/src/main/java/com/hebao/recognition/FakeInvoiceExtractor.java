package com.hebao.recognition;

import java.math.BigDecimal;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HexFormat;

public class FakeInvoiceExtractor implements InvoiceExtractor {

    @Override
    public InvoiceExtraction extract(byte[] fileBytes, String contentType) {
        String number = sha256(fileBytes).substring(0, 16);
        return new InvoiceExtraction(
                "",
                number,
                LocalDate.now(ZoneId.of("Asia/Shanghai")),
                "示例餐饮有限公司",
                "91310000MOCK00002X",
                "星澜科技",
                "91310000MOCK00001X",
                new BigDecimal("80.00"),
                new BigDecimal("8.00"),
                new BigDecimal("88.00"),
                "{\"source\":\"fake\",\"invoiceNumber\":\"" + number + "\"}"
        );
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception exception) {
            throw new RecognitionException("计算文件摘要失败", false, exception);
        }
    }
}

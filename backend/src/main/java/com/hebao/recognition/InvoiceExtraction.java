package com.hebao.recognition;

import java.math.BigDecimal;
import java.time.LocalDate;

public record InvoiceExtraction(
        String invoiceCode,
        String invoiceNumber,
        LocalDate invoiceDate,
        String sellerName,
        String sellerTaxNo,
        String buyerName,
        String buyerTaxNo,
        BigDecimal amount,
        BigDecimal tax,
        BigDecimal total,
        String rawResponse,
        int tamperRiskScore,
        String tamperNotes
) {
    public InvoiceExtraction(
            String invoiceCode,
            String invoiceNumber,
            LocalDate invoiceDate,
            String sellerName,
            String sellerTaxNo,
            String buyerName,
            String buyerTaxNo,
            BigDecimal amount,
            BigDecimal tax,
            BigDecimal total,
            String rawResponse
    ) {
        this(invoiceCode, invoiceNumber, invoiceDate, sellerName, sellerTaxNo, buyerName, buyerTaxNo,
                amount, tax, total, rawResponse, 0, null);
    }
}

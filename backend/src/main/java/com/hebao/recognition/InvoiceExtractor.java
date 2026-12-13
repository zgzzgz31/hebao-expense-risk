package com.hebao.recognition;

public interface InvoiceExtractor {

    InvoiceExtraction extract(byte[] fileBytes, String contentType);
}

package com.hebao.recognition;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

@Document("invoice_recognition")
@CompoundIndex(name = "idx_claim_created", def = "{'claimId': 1, 'createdAt': -1}")
public class InvoiceRecognitionDocument {

    @Id
    private String id;
    @Indexed
    private Long invoiceId;
    private Long claimId;
    private String modelName;
    private String extractorMode;
    private String traceId;
    private long durationMs;
    private boolean success;
    private String errorMessage;
    private String rawResponse;
    private InvoiceExtraction extracted;
    private Instant createdAt;

    public static InvoiceRecognitionDocument create(
            Long invoiceId,
            Long claimId,
            String modelName,
            String extractorMode,
            String traceId,
            long durationMs,
            InvoiceExtraction extracted
    ) {
        InvoiceRecognitionDocument document = new InvoiceRecognitionDocument();
        document.invoiceId = invoiceId;
        document.claimId = claimId;
        document.modelName = modelName;
        document.extractorMode = extractorMode;
        document.traceId = traceId;
        document.durationMs = durationMs;
        document.success = true;
        document.rawResponse = extracted == null ? null : extracted.rawResponse();
        document.extracted = extracted;
        document.createdAt = Instant.now();
        return document;
    }

    public static InvoiceRecognitionDocument create(Long invoiceId, Long claimId, String modelName, InvoiceExtraction extracted) {
        return create(invoiceId, claimId, modelName, "fake".equals(modelName) ? "mock" : "live", null, 0L, extracted);
    }

    public static InvoiceRecognitionDocument failure(
            Long claimId,
            String modelName,
            String extractorMode,
            String traceId,
            String errorMessage
    ) {
        InvoiceRecognitionDocument document = new InvoiceRecognitionDocument();
        document.claimId = claimId;
        document.modelName = modelName;
        document.extractorMode = extractorMode;
        document.traceId = traceId;
        document.durationMs = 0L;
        document.success = false;
        document.errorMessage = errorMessage;
        document.createdAt = Instant.now();
        return document;
    }

    public InvoiceRecognitionDocument maskedCopy(InvoiceExtraction maskedExtracted, String maskedErrorMessage) {
        InvoiceRecognitionDocument copy = new InvoiceRecognitionDocument();
        copy.id = this.id;
        copy.invoiceId = this.invoiceId;
        copy.claimId = this.claimId;
        copy.modelName = this.modelName;
        copy.extractorMode = this.extractorMode;
        copy.traceId = this.traceId;
        copy.durationMs = this.durationMs;
        copy.success = this.success;
        copy.errorMessage = maskedErrorMessage;
        copy.rawResponse = maskedExtracted == null ? null : maskedExtracted.rawResponse();
        copy.extracted = maskedExtracted;
        copy.createdAt = this.createdAt;
        return copy;
    }

    public String getId() {
        return id;
    }

    public Long getInvoiceId() {
        return invoiceId;
    }

    public Long getClaimId() {
        return claimId;
    }

    public String getModelName() {
        return modelName;
    }

    public String getExtractorMode() {
        return extractorMode;
    }

    public String getTraceId() {
        return traceId;
    }

    public long getDurationMs() {
        return durationMs;
    }

    public boolean isSuccess() {
        return success;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public String getRawResponse() {
        return rawResponse;
    }

    public InvoiceExtraction getExtracted() {
        return extracted;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}

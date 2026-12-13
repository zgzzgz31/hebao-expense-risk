package com.hebao.recognition;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * 混合识票引擎：优先零成本 PDF 数电票坐标分区解析；若检出 PDF 篡改嫌疑且在线 VLM 可用则自动升级视觉交叉复核。
 */
public class HybridInvoiceExtractor implements InvoiceExtractor {

    private static final Logger log = LoggerFactory.getLogger(HybridInvoiceExtractor.class);
    private static final BigDecimal AMOUNT_TOLERANCE = new BigDecimal("0.02");

    private final RecognitionProperties properties;
    private final PdfDigitalInvoiceParser pdfParser;
    private final OpenAiInvoiceExtractor openAiExtractor;
    private final FakeInvoiceExtractor fakeExtractor;

    public HybridInvoiceExtractor(
            RecognitionProperties properties,
            PdfDigitalInvoiceParser pdfParser,
            OpenAiInvoiceExtractor openAiExtractor,
            FakeInvoiceExtractor fakeExtractor
    ) {
        this.properties = properties;
        this.pdfParser = pdfParser;
        this.openAiExtractor = openAiExtractor;
        this.fakeExtractor = fakeExtractor;
    }

    @Override
    public InvoiceExtraction extract(byte[] fileBytes, String contentType) {
        return extractWithSource(fileBytes, contentType).extraction();
    }

    public ExtractionResult extractWithSource(byte[] fileBytes, String contentType) {
        if ("application/pdf".equalsIgnoreCase(contentType)) {
            Optional<InvoiceExtraction> parsed = pdfParser.tryParse(fileBytes);
            if (parsed.isPresent()) {
                InvoiceExtraction pdfExt = parsed.get();
                if (pdfExt.tamperRiskScore() >= 50 && properties.live()) {
                    try {
                        InvoiceExtraction vlmExt = openAiExtractor.extract(fileBytes, contentType);
                        return new ExtractionResult(mergePdfAndVlm(pdfExt, vlmExt), "pdf+vlm-verify");
                    } catch (Exception exception) {
                        log.warn("可疑 PDF 升级 VLM 交叉复核失败，保留 PDF 篡改评分: {}", exception.getMessage());
                    }
                }
                return new ExtractionResult(pdfExt, "pdf-text");
            }
        }
        if (properties.live()) {
            return new ExtractionResult(openAiExtractor.extract(fileBytes, contentType), "live-vlm");
        }
        return new ExtractionResult(fakeExtractor.extract(fileBytes, contentType), "mock");
    }

    private static InvoiceExtraction mergePdfAndVlm(InvoiceExtraction pdfExt, InvoiceExtraction vlmExt) {
        int mergedScore = Math.max(pdfExt.tamperRiskScore(), vlmExt.tamperRiskScore());
        String mergedNotes = vlmExt.tamperNotes() != null ? vlmExt.tamperNotes() : pdfExt.tamperNotes();
        if (pdfExt.total() != null && vlmExt.total() != null
                && pdfExt.total().subtract(vlmExt.total()).abs().compareTo(AMOUNT_TOLERANCE) > 0) {
            mergedScore = Math.max(mergedScore, 90);
            mergedNotes = "PDF 文本层金额(" + pdfExt.total() + ")与票面视觉渲染金额(" + vlmExt.total() + ")不一致，疑似篡改";
        }
        return new InvoiceExtraction(
                vlmExt.invoiceCode() != null ? vlmExt.invoiceCode() : pdfExt.invoiceCode(),
                vlmExt.invoiceNumber() != null ? vlmExt.invoiceNumber() : pdfExt.invoiceNumber(),
                vlmExt.invoiceDate() != null ? vlmExt.invoiceDate() : pdfExt.invoiceDate(),
                vlmExt.sellerName() != null ? vlmExt.sellerName() : pdfExt.sellerName(),
                vlmExt.sellerTaxNo() != null ? vlmExt.sellerTaxNo() : pdfExt.sellerTaxNo(),
                vlmExt.buyerName() != null ? vlmExt.buyerName() : pdfExt.buyerName(),
                vlmExt.buyerTaxNo() != null ? vlmExt.buyerTaxNo() : pdfExt.buyerTaxNo(),
                vlmExt.amount() != null ? vlmExt.amount() : pdfExt.amount(),
                vlmExt.tax() != null ? vlmExt.tax() : pdfExt.tax(),
                vlmExt.total() != null ? vlmExt.total() : pdfExt.total(),
                vlmExt.rawResponse(),
                mergedScore,
                mergedNotes
        );
    }

    public record ExtractionResult(InvoiceExtraction extraction, String sourceMode) {
    }
}

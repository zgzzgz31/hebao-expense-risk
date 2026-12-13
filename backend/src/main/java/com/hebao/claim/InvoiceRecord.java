package com.hebao.claim;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

@Entity
@Table(name = "invoice")
public class InvoiceRecord {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "claim_id", nullable = false)
    private Long claimId;

    @Column(name = "file_object_key", nullable = false)
    private String fileObjectKey;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "file_sha256", nullable = false, columnDefinition = "char(64)", length = 64)
    private String fileSha256;

    @Column(name = "content_type", nullable = false, length = 64)
    private String contentType;

    @Column(name = "file_original_name", length = 255)
    private String fileOriginalName;

    @Column(name = "normalized_no", length = 160)
    private String normalizedNo;

    @JdbcTypeCode(SqlTypes.TINYINT)
    @Column(name = "occupy_flag")
    private Integer occupyFlag;

    @Column(name = "recognized_code", length = 32)
    private String recognizedCode;

    @Column(name = "recognized_number", length = 32)
    private String recognizedNumber;

    @Column(name = "recognized_date")
    private LocalDate recognizedDate;

    @Column(name = "recognized_seller_name", length = 128)
    private String recognizedSellerName;

    @Column(name = "recognized_seller_tax_no", length = 32)
    private String recognizedSellerTaxNo;

    @Column(name = "recognized_buyer_name", length = 128)
    private String recognizedBuyerName;

    @Column(name = "recognized_buyer_tax_no", length = 32)
    private String recognizedBuyerTaxNo;

    @Column(name = "recognized_amount", precision = 12, scale = 2)
    private BigDecimal recognizedAmount;

    @Column(name = "recognized_tax", precision = 12, scale = 2)
    private BigDecimal recognizedTax;

    @Column(name = "recognized_total", precision = 12, scale = 2)
    private BigDecimal recognizedTotal;

    @Column(name = "confirmed_code", length = 32)
    private String confirmedCode;

    @Column(name = "confirmed_number", length = 32)
    private String confirmedNumber;

    @Column(name = "confirmed_date")
    private LocalDate confirmedDate;

    @Column(name = "confirmed_seller_name", length = 128)
    private String confirmedSellerName;

    @Column(name = "confirmed_seller_tax_no", length = 32)
    private String confirmedSellerTaxNo;

    @Column(name = "confirmed_buyer_name", length = 128)
    private String confirmedBuyerName;

    @Column(name = "confirmed_buyer_tax_no", length = 32)
    private String confirmedBuyerTaxNo;

    @Column(name = "confirmed_amount", precision = 12, scale = 2)
    private BigDecimal confirmedAmount;

    @Column(name = "confirmed_tax", precision = 12, scale = 2)
    private BigDecimal confirmedTax;

    @Column(name = "confirmed_total", precision = 12, scale = 2)
    private BigDecimal confirmedTotal;

    @Column(name = "confirmed_by")
    private Long confirmedBy;

    @Column(name = "confirmed_at")
    private Instant confirmedAt;

    @Column(name = "tamper_risk_score", nullable = false)
    private int tamperRiskScore;

    @Column(name = "tamper_notes", length = 255)
    private String tamperNotes;

    @Column(name = "effective_seller_tax_no", length = 32, insertable = false, updatable = false)
    private String effectiveSellerTaxNoCol;

    @Column(name = "effective_date", insertable = false, updatable = false)
    private LocalDate effectiveDateCol;

    @Column(name = "effective_seller_name", length = 128, insertable = false, updatable = false)
    private String effectiveSellerNameCol;

    public void applyRecognition(RecognitionFields fields, String normalizedNo) {
        this.recognizedCode = truncate(fields.code(), 32);
        this.recognizedNumber = truncate(fields.number(), 32);
        this.recognizedDate = fields.date();
        this.recognizedSellerName = truncate(fields.sellerName(), 128);
        this.recognizedSellerTaxNo = truncate(fields.sellerTaxNo(), 32);
        this.recognizedBuyerName = truncate(fields.buyerName(), 128);
        this.recognizedBuyerTaxNo = truncate(fields.buyerTaxNo(), 32);
        this.recognizedAmount = fields.amount();
        this.recognizedTax = fields.tax();
        this.recognizedTotal = fields.total();
        this.normalizedNo = truncate(normalizedNo, 160);
        this.occupyFlag = null;
    }

    public void copyRecognizedToConfirmed() {
        this.confirmedCode = this.recognizedCode;
        this.confirmedNumber = this.recognizedNumber;
        this.confirmedDate = this.recognizedDate;
        this.confirmedSellerName = this.recognizedSellerName;
        this.confirmedSellerTaxNo = this.recognizedSellerTaxNo;
        this.confirmedBuyerName = this.recognizedBuyerName;
        this.confirmedBuyerTaxNo = this.recognizedBuyerTaxNo;
        this.confirmedAmount = this.recognizedAmount;
        this.confirmedTax = this.recognizedTax;
        this.confirmedTotal = this.recognizedTotal;
        this.confirmedAt = Instant.now();
    }

    public void clearOccupy() {
        this.occupyFlag = null;
    }

    public void confirmFields(String buyerName, String invoiceNumber, BigDecimal total, Long operatorId) {
        confirmFields(
                this.recognizedCode,
                invoiceNumber,
                this.recognizedDate,
                this.recognizedSellerName,
                this.recognizedSellerTaxNo,
                buyerName,
                this.recognizedBuyerTaxNo,
                this.recognizedAmount,
                this.recognizedTax,
                total,
                operatorId
        );
    }

    public void confirmFields(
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
            Long operatorId
    ) {
        confirmFields(
                invoiceCode,
                invoiceNumber,
                invoiceDate,
                sellerName,
                sellerTaxNo,
                buyerName,
                buyerTaxNo,
                amount,
                tax,
                total,
                operatorId,
                false
        );
    }

    public void confirmFields(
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
            Long operatorId,
            boolean allowClear
    ) {
        this.confirmedCode = resolveText(invoiceCode, this.recognizedCode, 32, allowClear);
        this.confirmedNumber = resolveText(invoiceNumber, this.recognizedNumber, 32, allowClear);
        this.confirmedDate = allowClear ? invoiceDate : (invoiceDate != null ? invoiceDate : this.recognizedDate);
        this.confirmedSellerName = resolveText(sellerName, this.recognizedSellerName, 128, allowClear);
        this.confirmedSellerTaxNo = resolveText(sellerTaxNo, this.recognizedSellerTaxNo, 32, allowClear);
        this.confirmedBuyerName = resolveText(buyerName, this.recognizedBuyerName, 128, allowClear);
        this.confirmedBuyerTaxNo = resolveText(buyerTaxNo, this.recognizedBuyerTaxNo, 32, allowClear);
        this.confirmedAmount = allowClear ? amount : (amount != null ? amount : this.recognizedAmount);
        this.confirmedTax = allowClear ? tax : (tax != null ? tax : this.recognizedTax);
        this.confirmedTotal = allowClear ? total : (total != null ? total : this.recognizedTotal);
        this.confirmedBy = operatorId;
        this.confirmedAt = Instant.now();
        if (this.confirmedNumber != null && !this.confirmedNumber.isBlank()) {
            String code = this.confirmedCode == null ? "" : this.confirmedCode.trim();
            this.normalizedNo = truncate(code + "#" + this.confirmedNumber.trim(), 160);
        } else {
            this.normalizedNo = "hash:" + fileSha256;
        }
        this.occupyFlag = 1;
    }

    private static String resolveText(String input, String fallback, int maxLen, boolean allowClear) {
        if (allowClear) {
            if (input == null || input.isBlank()) {
                return null;
            }
            return truncate(input.trim(), maxLen);
        }
        if (input == null) {
            return truncate(fallback, maxLen);
        }
        if (input.isBlank()) {
            return null;
        }
        return truncate(input.trim(), maxLen);
    }

    private static String truncate(String value, int maxLen) {
        if (value == null) {
            return null;
        }
        return value.length() > maxLen ? value.substring(0, maxLen) : value;
    }

    public boolean isConfirmed() {
        return confirmedAt != null;
    }

    public void markOccupied() {
        this.occupyFlag = 1;
    }

    public String normalizedNoOfRecognition() {
        if (recognizedNumber != null && !recognizedNumber.isBlank()) {
            String code = recognizedCode == null ? "" : recognizedCode.trim();
            return truncate(code + "#" + recognizedNumber.trim(), 160);
        }
        return "hash:" + fileSha256;
    }

    public String effectiveCode() {
        return isConfirmed() ? confirmedCode : (confirmedCode != null ? confirmedCode : recognizedCode);
    }

    public String effectiveNumber() {
        return isConfirmed() ? confirmedNumber : (confirmedNumber != null ? confirmedNumber : recognizedNumber);
    }

    public LocalDate effectiveDate() {
        return isConfirmed() ? confirmedDate : (confirmedDate != null ? confirmedDate : recognizedDate);
    }

    public String effectiveSellerNameValue() {
        return isConfirmed() ? confirmedSellerName : (confirmedSellerName != null ? confirmedSellerName : recognizedSellerName);
    }

    public String effectiveSellerTaxNo() {
        return isConfirmed() ? confirmedSellerTaxNo : (confirmedSellerTaxNo != null ? confirmedSellerTaxNo : recognizedSellerTaxNo);
    }

    public String effectiveBuyerName() {
        return isConfirmed() ? confirmedBuyerName : (confirmedBuyerName != null ? confirmedBuyerName : recognizedBuyerName);
    }

    public String effectiveBuyerTaxNo() {
        return isConfirmed() ? confirmedBuyerTaxNo : (confirmedBuyerTaxNo != null ? confirmedBuyerTaxNo : recognizedBuyerTaxNo);
    }

    public BigDecimal effectiveAmount() {
        return isConfirmed() ? confirmedAmount : (confirmedAmount != null ? confirmedAmount : recognizedAmount);
    }

    public BigDecimal effectiveTax() {
        return isConfirmed() ? confirmedTax : (confirmedTax != null ? confirmedTax : recognizedTax);
    }

    public BigDecimal effectiveTotal() {
        return isConfirmed() ? confirmedTotal : (confirmedTotal != null ? confirmedTotal : recognizedTotal);
    }

    public static InvoiceRecord fromFile(Long claimId, String objectKey, String sha256, String contentType) {
        return fromFile(claimId, objectKey, sha256, contentType, null);
    }

    public static InvoiceRecord fromFile(
            Long claimId,
            String objectKey,
            String sha256,
            String contentType,
            String originalName
    ) {
        InvoiceRecord invoice = new InvoiceRecord();
        invoice.claimId = claimId;
        invoice.fileObjectKey = objectKey;
        invoice.fileSha256 = sha256;
        invoice.contentType = contentType;
        invoice.fileOriginalName = originalName;
        return invoice;
    }

    public void updateFileReference(String objectKey, String contentType, String originalName) {
        this.fileObjectKey = objectKey;
        this.contentType = contentType;
        this.fileOriginalName = originalName;
    }

    public Long getId() {
        return id;
    }

    public Long getClaimId() {
        return claimId;
    }

    public String getFileObjectKey() {
        return fileObjectKey;
    }

    public String getFileSha256() {
        return fileSha256;
    }

    public String getContentType() {
        return contentType;
    }

    public String getFileOriginalName() {
        return fileOriginalName;
    }

    public String getRecognizedCode() {
        return recognizedCode;
    }

    public String getRecognizedNumber() {
        return recognizedNumber;
    }

    public LocalDate getRecognizedDate() {
        return recognizedDate;
    }

    public String getRecognizedSellerName() {
        return recognizedSellerName;
    }

    public String getRecognizedSellerTaxNo() {
        return recognizedSellerTaxNo;
    }

    public String getRecognizedBuyerName() {
        return recognizedBuyerName;
    }

    public String getRecognizedBuyerTaxNo() {
        return recognizedBuyerTaxNo;
    }

    public BigDecimal getRecognizedAmount() {
        return recognizedAmount;
    }

    public BigDecimal getRecognizedTax() {
        return recognizedTax;
    }

    public BigDecimal getRecognizedTotal() {
        return recognizedTotal;
    }

    public String getConfirmedCode() {
        return confirmedCode;
    }

    public String getConfirmedNumber() {
        return confirmedNumber;
    }

    public LocalDate getConfirmedDate() {
        return confirmedDate;
    }

    public String getConfirmedSellerName() {
        return confirmedSellerName;
    }

    public String getConfirmedSellerTaxNo() {
        return confirmedSellerTaxNo;
    }

    public String getConfirmedBuyerName() {
        return confirmedBuyerName;
    }

    public String getConfirmedBuyerTaxNo() {
        return confirmedBuyerTaxNo;
    }

    public BigDecimal getConfirmedAmount() {
        return confirmedAmount;
    }

    public BigDecimal getConfirmedTax() {
        return confirmedTax;
    }

    public BigDecimal getConfirmedTotal() {
        return confirmedTotal;
    }

    public void applyTamper(int score, String notes) {
        this.tamperRiskScore = Math.max(0, Math.min(100, score));
        if (notes != null && notes.length() > 250) {
            this.tamperNotes = notes.substring(0, 250);
        } else {
            this.tamperNotes = notes;
        }
    }

    public int getTamperRiskScore() {
        return tamperRiskScore;
    }

    public String getTamperNotes() {
        return tamperNotes;
    }

    public Integer getOccupyFlag() {
        return occupyFlag;
    }

    public String getNormalizedNo() {
        return normalizedNo;
    }

    public record RecognitionFields(
            String code,
            String number,
            LocalDate date,
            String sellerName,
            String sellerTaxNo,
            String buyerName,
            String buyerTaxNo,
            BigDecimal amount,
            BigDecimal tax,
            BigDecimal total
    ) {
        public RecognitionFields(
                String code,
                String number,
                LocalDate date,
                String sellerName,
                String sellerTaxNo,
                String buyerName,
                BigDecimal amount,
                BigDecimal tax,
                BigDecimal total
        ) {
            this(code, number, date, sellerName, sellerTaxNo, buyerName, null, amount, tax, total);
        }
    }
}

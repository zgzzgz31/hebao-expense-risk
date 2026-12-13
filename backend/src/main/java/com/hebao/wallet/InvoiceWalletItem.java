package com.hebao.wallet;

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
@Table(name = "invoice_wallet")
public class InvoiceWalletItem {

    public static final String AVAILABLE = "AVAILABLE";
    public static final String USED = "USED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "uploaded_file_id", nullable = false)
    private Long uploadedFileId;

    @Column(name = "file_object_key", nullable = false, length = 255)
    private String fileObjectKey;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "file_sha256", nullable = false, columnDefinition = "char(64)", length = 64)
    private String fileSha256;

    @Column(name = "content_type", nullable = false, length = 64)
    private String contentType;

    @Column(name = "file_original_name", nullable = false, length = 255)
    private String fileOriginalName;

    @Column(name = "invoice_code", length = 32)
    private String invoiceCode;

    @Column(name = "invoice_number", length = 32)
    private String invoiceNumber;

    @Column(name = "invoice_date")
    private LocalDate invoiceDate;

    @Column(name = "seller_name", length = 128)
    private String sellerName;

    @Column(name = "seller_tax_no", length = 32)
    private String sellerTaxNo;

    @Column(name = "buyer_name", length = 128)
    private String buyerName;

    @Column(name = "buyer_tax_no", length = 32)
    private String buyerTaxNo;

    @Column(precision = 12, scale = 2)
    private BigDecimal amount;

    @Column(precision = 12, scale = 2)
    private BigDecimal tax;

    @Column(precision = 12, scale = 2)
    private BigDecimal total;

    @Column(name = "tamper_risk_score", nullable = false)
    private int tamperRiskScore;

    @Column(name = "tamper_notes", length = 255)
    private String tamperNotes;

    @Column(name = "suggested_expense_type_id")
    private Long suggestedExpenseTypeId;

    @Column(name = "source_mode", length = 32)
    private String sourceMode;

    @Column(nullable = false, length = 16)
    private String status;

    @Column(name = "claim_id")
    private Long claimId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public static InvoiceWalletItem create(
            Long userId,
            Long uploadedFileId,
            String fileObjectKey,
            String fileSha256,
            String contentType,
            String fileOriginalName,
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
            int tamperRiskScore,
            String tamperNotes,
            Long suggestedExpenseTypeId,
            String sourceMode
    ) {
        Instant now = Instant.now();
        InvoiceWalletItem item = new InvoiceWalletItem();
        item.userId = userId;
        item.uploadedFileId = uploadedFileId;
        item.fileObjectKey = fileObjectKey;
        item.fileSha256 = fileSha256;
        item.contentType = contentType;
        item.fileOriginalName = fileOriginalName;
        item.invoiceCode = invoiceCode;
        item.invoiceNumber = invoiceNumber;
        item.invoiceDate = invoiceDate;
        item.sellerName = sellerName;
        item.sellerTaxNo = sellerTaxNo;
        item.buyerName = buyerName;
        item.buyerTaxNo = buyerTaxNo;
        item.amount = amount;
        item.tax = tax;
        item.total = total;
        item.tamperRiskScore = Math.max(0, Math.min(100, tamperRiskScore));
        item.tamperNotes = tamperNotes != null && tamperNotes.length() > 250 ? tamperNotes.substring(0, 250) : tamperNotes;
        item.suggestedExpenseTypeId = suggestedExpenseTypeId;
        item.sourceMode = sourceMode;
        item.status = AVAILABLE;
        item.createdAt = now;
        item.updatedAt = now;
        return item;
    }

    public void markUsed(Long claimId) {
        this.status = USED;
        this.claimId = claimId;
        this.updatedAt = Instant.now();
    }

    public void releaseToAvailable() {
        this.status = AVAILABLE;
        this.claimId = null;
        this.updatedAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public Long getUserId() {
        return userId;
    }

    public Long getUploadedFileId() {
        return uploadedFileId;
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

    public String getInvoiceCode() {
        return invoiceCode;
    }

    public String getInvoiceNumber() {
        return invoiceNumber;
    }

    public LocalDate getInvoiceDate() {
        return invoiceDate;
    }

    public String getSellerName() {
        return sellerName;
    }

    public String getSellerTaxNo() {
        return sellerTaxNo;
    }

    public String getBuyerName() {
        return buyerName;
    }

    public String getBuyerTaxNo() {
        return buyerTaxNo;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public BigDecimal getTax() {
        return tax;
    }

    public BigDecimal getTotal() {
        return total;
    }

    public int getTamperRiskScore() {
        return tamperRiskScore;
    }

    public String getTamperNotes() {
        return tamperNotes;
    }

    public Long getSuggestedExpenseTypeId() {
        return suggestedExpenseTypeId;
    }

    public String getSourceMode() {
        return sourceMode;
    }

    public String getStatus() {
        return status;
    }

    public Long getClaimId() {
        return claimId;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}

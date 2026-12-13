package com.hebao.claim;

import com.hebao.common.ApiResponse;
import com.hebao.recognition.InvoiceRecognitionDocument;
import com.hebao.risk.AiAssistantService;
import com.hebao.risk.RiskAuditSnapshotDocument;
import jakarta.validation.Valid;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;

@RestController
@RequestMapping("/api/claims")
public class ClaimController {

    private final ClaimService claimService;

    public ClaimController(ClaimService claimService) {
        this.claimService = claimService;
    }

    @GetMapping
    public ApiResponse<List<ClaimService.ClaimSummary>> list() {
        return ApiResponse.ok(claimService.list());
    }

    @GetMapping("/page")
    public ApiResponse<ClaimService.PageResult<ClaimService.ClaimSummary>> page(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String riskLevel,
            @RequestParam(required = false) Long expenseTypeId,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size
    ) {
        return ApiResponse.ok(claimService.page(status, riskLevel, expenseTypeId, keyword, page, size));
    }

    @GetMapping("/export")
    public ResponseEntity<byte[]> export(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String riskLevel,
            @RequestParam(required = false) Long expenseTypeId,
            @RequestParam(required = false) String keyword
    ) {
        byte[] csv = claimService.exportCsv(status, riskLevel, expenseTypeId, keyword);
        return ResponseEntity.ok()
                .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename("claims-export.csv", StandardCharsets.UTF_8).build().toString()
                )
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(csv);
    }

    @GetMapping("/{id}")
    public ApiResponse<ClaimService.ClaimDetail> detail(@PathVariable Long id) {
        return ApiResponse.ok(claimService.detail(id));
    }

    @GetMapping("/{id}/invoices/{invoiceId}/file")
    public ResponseEntity<InputStreamResource> invoiceFile(@PathVariable Long id, @PathVariable Long invoiceId) {
        ClaimService.InvoiceStream file = claimService.openInvoiceStream(id, invoiceId);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(5, TimeUnit.MINUTES).cachePrivate())
                .eTag("\"" + file.sha256() + "\"")
                .contentType(MediaType.parseMediaType(file.contentType()))
                .body(new InputStreamResource(file.stream()));
    }

    @GetMapping("/{id}/invoices/{invoiceId}/presigned-url")
    public ApiResponse<PresignedUrlView> presignedUrl(@PathVariable Long id, @PathVariable Long invoiceId) {
        return ApiResponse.ok(new PresignedUrlView(claimService.presignedInvoiceUrl(id, invoiceId), 300));
    }

    @GetMapping("/{id}/voucher")
    public ResponseEntity<InputStreamResource> voucher(@PathVariable Long id) {
        ClaimService.VoucherStream voucher = claimService.openVoucherStream(id);
        return ResponseEntity.ok()
                .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(voucher.filename(), StandardCharsets.UTF_8).build().toString()
                )
                .contentType(MediaType.APPLICATION_PDF)
                .body(new InputStreamResource(voucher.stream()));
    }

    @GetMapping("/{id}/recognitions")
    public ApiResponse<List<InvoiceRecognitionDocument>> recognitions(@PathVariable Long id) {
        return ApiResponse.ok(claimService.recognitions(id));
    }

    @GetMapping("/{id}/audit-snapshots")
    public ApiResponse<List<RiskAuditSnapshotDocument>> auditSnapshots(@PathVariable Long id) {
        return ApiResponse.ok(claimService.auditSnapshots(id));
    }

    @PostMapping
    public ApiResponse<ClaimService.ClaimCreated> create(@Valid @RequestBody ClaimService.CreateClaimRequest request) {
        return ApiResponse.ok(claimService.create(request));
    }

    @PostMapping("/{id}/retry-recognition")
    public ApiResponse<Void> retryRecognition(@PathVariable Long id) {
        claimService.retryRecognition(id);
        return ApiResponse.ok(null);
    }

    @PostMapping("/{id}/ai-copilot")
    public ApiResponse<AiAssistantService.AuditCopilotView> aiCopilot(@PathVariable Long id) {
        return ApiResponse.ok(claimService.aiCopilot(id));
    }

    public record PresignedUrlView(String url, int expirySeconds) {
    }
}

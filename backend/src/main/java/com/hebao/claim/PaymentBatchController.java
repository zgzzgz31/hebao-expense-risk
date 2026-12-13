package com.hebao.claim;

import com.hebao.common.ApiResponse;
import jakarta.validation.Valid;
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

@RestController
@RequestMapping("/api/finance/payments")
public class PaymentBatchController {

    private final PaymentBatchService paymentBatchService;

    public PaymentBatchController(PaymentBatchService paymentBatchService) {
        this.paymentBatchService = paymentBatchService;
    }

    @GetMapping(value = "/batches", params = "!page")
    public ApiResponse<List<PaymentBatchService.PaymentBatchView>> listBatches() {
        return ApiResponse.ok(paymentBatchService.listBatches());
    }

    @GetMapping(value = "/batches", params = "page")
    public ApiResponse<ClaimService.PageResult<PaymentBatchService.PaymentBatchView>> pageBatches(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size
    ) {
        return ApiResponse.ok(paymentBatchService.pageBatches(page, size));
    }

    @GetMapping("/batches/page")
    public ApiResponse<ClaimService.PageResult<PaymentBatchService.PaymentBatchView>> pageBatchesAlias(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size
    ) {
        return ApiResponse.ok(paymentBatchService.pageBatches(page, size));
    }

    @PostMapping("/batch")
    public ApiResponse<PaymentBatchService.PaymentBatchView> createBatch(
            @Valid @RequestBody PaymentBatchService.CreateBatchRequest request
    ) {
        return ApiResponse.ok(paymentBatchService.createAndExecuteBatch(request));
    }

    @PostMapping("/batches/{id}/retry")
    public ApiResponse<PaymentBatchService.PaymentBatchView> retryBatch(
            @PathVariable Long id,
            @RequestBody(required = false) PaymentBatchService.RetryBatchRequest request
    ) {
        String bankRef = request == null ? null : request.bankRef();
        return ApiResponse.ok(paymentBatchService.retryBatch(id, bankRef));
    }

    @GetMapping("/batches/{id}/export")
    public ResponseEntity<byte[]> exportBatch(@PathVariable Long id) {
        byte[] csv = paymentBatchService.exportBatchCsv(id);
        return ResponseEntity.ok()
                .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename("payment-batch-" + id + ".csv", StandardCharsets.UTF_8).build().toString()
                )
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(csv);
    }
}

package com.hebao.claim;

import com.hebao.common.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
public class ReviewController {

    private final ReviewService reviewService;

    public ReviewController(ReviewService reviewService) {
        this.reviewService = reviewService;
    }

    @GetMapping("/api/finance/claims")
    public ApiResponse<List<ClaimService.ClaimSummary>> financeQueue() {
        return ApiResponse.ok(reviewService.financeQueue());
    }

    @GetMapping("/api/finance/payouts")
    public ApiResponse<List<ClaimService.ClaimSummary>> financePayouts() {
        return ApiResponse.ok(reviewService.financePayouts());
    }

    @GetMapping(value = "/api/finance/history", params = "!page")
    public ApiResponse<List<ClaimService.ClaimSummary>> financeHistory() {
        return ApiResponse.ok(reviewService.financeHistory());
    }

    @GetMapping(value = "/api/finance/history", params = "page")
    public ApiResponse<ClaimService.PageResult<ClaimService.ClaimSummary>> financeHistoryPage(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size
    ) {
        return ApiResponse.ok(reviewService.financeHistoryPage(page, size));
    }

    @GetMapping("/api/finance/history/page")
    public ApiResponse<ClaimService.PageResult<ClaimService.ClaimSummary>> financeHistoryPageAlias(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size
    ) {
        return ApiResponse.ok(reviewService.financeHistoryPage(page, size));
    }

    @PostMapping("/api/finance/claims/{id}/confirm")
    public ApiResponse<Void> confirm(@PathVariable Long id, @Valid @RequestBody ConfirmBody body) {
        reviewService.confirm(id, body.invoices());
        return ApiResponse.ok(null);
    }

    @PostMapping("/api/finance/claims/{id}/reject")
    public ApiResponse<Void> rejectByFinance(@PathVariable Long id, @Valid @RequestBody ReasonBody body) {
        reviewService.rejectByFinance(id, body.reason());
        return ApiResponse.ok(null);
    }

    @PostMapping("/api/finance/claims/{id}/pay")
    public ApiResponse<Void> pay(@PathVariable Long id, @Valid @RequestBody PayBody body) {
        reviewService.pay(id, body.paymentRef());
        return ApiResponse.ok(null);
    }

    @GetMapping("/api/approvals")
    public ApiResponse<List<ClaimService.ClaimSummary>> approvals() {
        return ApiResponse.ok(reviewService.approvalQueue());
    }

    @PostMapping("/api/approvals/{id}/approve")
    public ApiResponse<Void> approve(@PathVariable Long id) {
        reviewService.approve(id);
        return ApiResponse.ok(null);
    }

    @PostMapping("/api/approvals/batch-approve")
    public ApiResponse<ReviewService.BatchApproveResult> batchApprove(@Valid @RequestBody BatchApproveBody body) {
        return ApiResponse.ok(reviewService.batchApprove(body.claimIds()));
    }

    @PostMapping("/api/approvals/{id}/reject")
    public ApiResponse<Void> rejectByManager(@PathVariable Long id, @Valid @RequestBody ReasonBody body) {
        reviewService.rejectByManager(id, body.reason());
        return ApiResponse.ok(null);
    }

    @PostMapping("/api/claims/{id}/cancel")
    public ApiResponse<Void> cancel(@PathVariable Long id) {
        reviewService.cancel(id);
        return ApiResponse.ok(null);
    }

    public record ConfirmBody(@NotEmpty List<ReviewService.InvoiceConfirm> invoices) {
    }

    public record ReasonBody(@NotBlank String reason) {
    }

    public record PayBody(@NotBlank String paymentRef) {
    }

    public record BatchApproveBody(@NotEmpty List<Long> claimIds) {
    }
}

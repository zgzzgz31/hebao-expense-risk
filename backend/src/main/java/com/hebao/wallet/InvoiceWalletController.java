package com.hebao.wallet;

import com.hebao.common.ApiResponse;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

@RestController
@RequestMapping("/api/wallet")
public class InvoiceWalletController {

    private final InvoiceWalletService walletService;

    public InvoiceWalletController(InvoiceWalletService walletService) {
        this.walletService = walletService;
    }

    @GetMapping
    public ApiResponse<List<InvoiceWalletService.WalletItemView>> list(
            @RequestParam(required = false) String status
    ) {
        return ApiResponse.ok(walletService.list(status));
    }

    @PostMapping("/upload")
    public ApiResponse<InvoiceWalletService.WalletItemView> upload(@RequestParam("file") MultipartFile file) {
        return ApiResponse.ok(walletService.uploadToWallet(file));
    }

    @GetMapping("/{id}/file")
    public ResponseEntity<InputStreamResource> file(@PathVariable Long id) {
        InvoiceWalletService.WalletFileStream stream = walletService.openFile(id);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(stream.contentType()))
                .body(new InputStreamResource(stream.stream()));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        walletService.delete(id);
        return ApiResponse.ok(null);
    }
}

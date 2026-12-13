package com.hebao.file;

import com.hebao.common.ApiResponse;
import com.hebao.recognition.InvoicePreRecognitionService;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/files")
public class FileController {

    private final FileStorageService fileStorageService;
    private final InvoicePreRecognitionService preRecognitionService;

    public FileController(
            FileStorageService fileStorageService,
            InvoicePreRecognitionService preRecognitionService
    ) {
        this.fileStorageService = fileStorageService;
        this.preRecognitionService = preRecognitionService;
    }

    @PostMapping
    public ApiResponse<FileStorageService.UploadedFileView> upload(@RequestParam("file") MultipartFile file) {
        return ApiResponse.ok(fileStorageService.store(file));
    }

    @PostMapping("/pre-recognize")
    public ApiResponse<InvoicePreRecognitionService.PreRecognizeView> preRecognize(@RequestParam("file") MultipartFile file) {
        return ApiResponse.ok(preRecognitionService.uploadAndRecognize(file));
    }

    @PostMapping("/{id}/pre-recognize")
    public ApiResponse<InvoicePreRecognitionService.PreRecognizeView> preRecognizeExisting(@PathVariable Long id) {
        return ApiResponse.ok(preRecognitionService.recognizeByFileId(id));
    }
}

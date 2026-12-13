package com.hebao.file;

import com.hebao.claim.InvoiceRecordRepository;
import com.hebao.common.RedisLockService;
import com.hebao.config.MinioProperties;
import com.hebao.wallet.InvoiceWalletRepository;
import io.minio.MinioClient;
import io.minio.RemoveObjectArgs;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

@Service
public class OrphanFileCleanup {

    private static final Logger log = LoggerFactory.getLogger(OrphanFileCleanup.class);

    private final UploadedFileRepository uploadedFileRepository;
    private final InvoiceWalletRepository invoiceWalletRepository;
    private final InvoiceRecordRepository invoiceRecordRepository;
    private final MinioClient minioClient;
    private final MinioProperties minioProperties;
    private final RedisLockService redisLockService;

    public OrphanFileCleanup(
            UploadedFileRepository uploadedFileRepository,
            InvoiceWalletRepository invoiceWalletRepository,
            InvoiceRecordRepository invoiceRecordRepository,
            MinioClient minioClient,
            MinioProperties minioProperties,
            RedisLockService redisLockService
    ) {
        this.uploadedFileRepository = uploadedFileRepository;
        this.invoiceWalletRepository = invoiceWalletRepository;
        this.invoiceRecordRepository = invoiceRecordRepository;
        this.minioClient = minioClient;
        this.minioProperties = minioProperties;
        this.redisLockService = redisLockService;
    }

    @Scheduled(cron = "0 0 3 * * *")
    public void cleanup() {
        redisLockService.executeWithLock("lock:job:orphan-cleanup", Duration.ofMinutes(10), () -> {
            List<UploadedFile> stale = uploadedFileRepository.findByClaimIdIsNullAndCreatedAtBefore(
                    Instant.now().minus(24, ChronoUnit.HOURS));
            for (UploadedFile file : stale) {
                // 豁免电子票夹关联原件以及历史已驳回/已撤回单据在 invoice 表仍保留审计引用的原件
                if (invoiceWalletRepository.existsByUploadedFileId(file.getId())
                        || invoiceRecordRepository.existsByFileObjectKey(file.getObjectKey())) {
                    continue;
                }
                try {
                    minioClient.removeObject(RemoveObjectArgs.builder()
                            .bucket(minioProperties.bucket())
                            .object(file.getObjectKey())
                            .build());
                } catch (Exception exception) {
                    log.warn("删除对象失败 key={}", file.getObjectKey());
                }
                uploadedFileRepository.delete(file);
            }
        });
    }
}

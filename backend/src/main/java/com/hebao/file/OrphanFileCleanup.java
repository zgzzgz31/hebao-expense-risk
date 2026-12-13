package com.hebao.file;

import com.hebao.common.RedisLockService;
import com.hebao.config.MinioProperties;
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

/**
 * 定时孤儿文件清理任务：单条 NOT EXISTS SQL 下推过滤电子票夹与历史发票原件引用，消除 1+2N 逐行查询。
 */
@Service
public class OrphanFileCleanup {

    private static final Logger log = LoggerFactory.getLogger(OrphanFileCleanup.class);
    private static final int BATCH_SIZE = 200;

    private final UploadedFileRepository uploadedFileRepository;
    private final MinioClient minioClient;
    private final MinioProperties minioProperties;
    private final RedisLockService redisLockService;

    public OrphanFileCleanup(
            UploadedFileRepository uploadedFileRepository,
            MinioClient minioClient,
            MinioProperties minioProperties,
            RedisLockService redisLockService
    ) {
        this.uploadedFileRepository = uploadedFileRepository;
        this.minioClient = minioClient;
        this.minioProperties = minioProperties;
        this.redisLockService = redisLockService;
    }

    @Scheduled(cron = "0 0 3 * * *")
    public void cleanup() {
        redisLockService.executeWithLock("lock:job:orphan-cleanup", Duration.ofMinutes(10), () -> {
            Instant cutoff = Instant.now().minus(24, ChronoUnit.HOURS);
            for (int round = 0; round < 20; round++) {
                List<UploadedFile> orphans = uploadedFileRepository.findOrphanCandidates(cutoff, BATCH_SIZE);
                if (orphans.isEmpty()) {
                    break;
                }
                for (UploadedFile file : orphans) {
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
                if (orphans.size() < BATCH_SIZE) {
                    break;
                }
            }
        });
    }
}

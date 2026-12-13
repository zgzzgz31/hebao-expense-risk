package com.hebao.file;

import com.hebao.common.BusinessException;
import com.hebao.common.RedisRateLimiter;
import com.hebao.config.MinioProperties;
import com.hebao.user.AppUser;
import com.hebao.user.CurrentUser;
import io.minio.BucketExistsArgs;
import io.minio.GetObjectArgs;
import io.minio.GetPresignedObjectUrlArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.http.Method;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Service
public class FileStorageService {

    private static final Set<String> ALLOWED_TYPES = Set.of("image/jpeg", "image/jpg", "image/png", "application/pdf");
    private static final long MAX_BYTES = 10L * 1024 * 1024;

    private final MinioClient minioClient;
    private final MinioClient presignMinioClient;
    private final MinioProperties minioProperties;
    private final UploadedFileRepository uploadedFileRepository;
    private final CurrentUser currentUser;
    private final RedisRateLimiter rateLimiter;

    public FileStorageService(
            MinioClient minioClient,
            @Qualifier("presignMinioClient") MinioClient presignMinioClient,
            MinioProperties minioProperties,
            UploadedFileRepository uploadedFileRepository,
            CurrentUser currentUser,
            RedisRateLimiter rateLimiter
    ) {
        this.minioClient = minioClient;
        this.presignMinioClient = presignMinioClient;
        this.minioProperties = minioProperties;
        this.uploadedFileRepository = uploadedFileRepository;
        this.currentUser = currentUser;
        this.rateLimiter = rateLimiter;
    }

    public UploadedFileView store(MultipartFile file) {
        PreparedUpload prepared = prepareAndValidate(file);
        UploadedFile saved = storePrepared(prepared);
        return new UploadedFileView(saved.getId(), saved.getOriginalName(), saved.getContentType(), saved.getSizeBytes());
    }

    /**
     * 在写入 MinIO 之前完成用户鉴权、限流、文件头魔数校验与内存 SHA-256 计算，避免重复文件产生孤儿对象。
     */
    public PreparedUpload prepareAndValidate(MultipartFile file) {
        AppUser user = currentUser.require();
        if (!CurrentUser.canSubmit(user)) {
            throw new BusinessException(403, "当前账号不能上传发票");
        }
        rateLimiter.checkLimit("rate:upload:" + user.getId(), 30, 60);
        if (file == null || file.isEmpty()) {
            throw new BusinessException(400, "请选择发票文件");
        }
        if (file.getSize() > MAX_BYTES) {
            throw new BusinessException(400, "单个文件不能超过 10MB");
        }
        String contentType = normalizeType(file.getContentType());
        if (!ALLOWED_TYPES.contains(contentType)) {
            throw new BusinessException(400, "只支持 jpg、png、pdf");
        }
        try {
            byte[] bytes = file.getBytes();
            if (!matchesMagicBytes(bytes, contentType)) {
                throw new BusinessException(400, "文件内容与声明类型不匹配，请上传真实的 jpg、png 或 pdf");
            }
            String hash = sha256(bytes);
            String originalName = file.getOriginalFilename() == null ? "invoice" : file.getOriginalFilename();
            return new PreparedUpload(user.getId(), bytes, hash, contentType, originalName);
        } catch (BusinessException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new BusinessException(500, "文件读取校验失败");
        }
    }

    public UploadedFile storePrepared(PreparedUpload prepared) {
        try {
            ensureBucketExists();
            String objectKey = "invoices/" + prepared.uploaderId() + "/" + UUID.randomUUID() + extension(prepared.contentType());
            minioClient.putObject(PutObjectArgs.builder()
                    .bucket(minioProperties.bucket())
                    .object(objectKey)
                    .stream(new ByteArrayInputStream(prepared.bytes()), prepared.bytes().length, -1)
                    .contentType(prepared.contentType())
                    .userMetadata(Map.of(
                            "sha256", prepared.sha256(),
                            "uploader", String.valueOf(prepared.uploaderId())
                    ))
                    .build());
            return uploadedFileRepository.save(UploadedFile.create(
                    objectKey,
                    prepared.sha256(),
                    prepared.contentType(),
                    prepared.originalName(),
                    prepared.bytes().length,
                    prepared.uploaderId()
            ));
        } catch (BusinessException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new BusinessException(500, "文件上传失败");
        }
    }

    public void deleteUploadedQuietly(UploadedFile uploaded) {
        if (uploaded == null) {
            return;
        }
        try {
            minioClient.removeObject(RemoveObjectArgs.builder()
                    .bucket(minioProperties.bucket())
                    .object(uploaded.getObjectKey())
                    .build());
        } catch (Exception ignored) {
        }
        try {
            if (uploaded.getId() != null) {
                uploadedFileRepository.deleteById(uploaded.getId());
            }
        } catch (Exception ignored) {
        }
    }

    public byte[] read(String objectKey) {
        try (InputStream input = openStream(objectKey)) {
            return input.readAllBytes();
        } catch (BusinessException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new BusinessException(500, "读取发票文件失败");
        }
    }

    public InputStream openStream(String objectKey) {
        try {
            return minioClient.getObject(GetObjectArgs.builder()
                    .bucket(minioProperties.bucket())
                    .object(objectKey)
                    .build());
        } catch (Exception exception) {
            throw new BusinessException(500, "读取发票文件失败");
        }
    }

    public String presignedUrl(String objectKey, int expirySeconds) {
        try {
            return presignMinioClient.getPresignedObjectUrl(GetPresignedObjectUrlArgs.builder()
                    .method(Method.GET)
                    .bucket(minioProperties.bucket())
                    .object(objectKey)
                    .expiry(expirySeconds, TimeUnit.SECONDS)
                    .build());
        } catch (Exception exception) {
            throw new BusinessException(500, "生成发票预览链接失败");
        }
    }

    private void ensureBucketExists() throws Exception {
        boolean exists = minioClient.bucketExists(BucketExistsArgs.builder().bucket(minioProperties.bucket()).build());
        if (!exists) {
            minioClient.makeBucket(MakeBucketArgs.builder().bucket(minioProperties.bucket()).build());
        }
    }

    private static boolean matchesMagicBytes(byte[] bytes, String contentType) {
        if (bytes == null) {
            return false;
        }
        return switch (contentType) {
            case "image/jpeg", "image/jpg" -> bytes.length >= 3
                    && (bytes[0] & 0xFF) == 0xFF
                    && (bytes[1] & 0xFF) == 0xD8
                    && (bytes[2] & 0xFF) == 0xFF;
            case "image/png" -> bytes.length >= 8
                    && (bytes[0] & 0xFF) == 0x89
                    && bytes[1] == 0x50
                    && bytes[2] == 0x4E
                    && bytes[3] == 0x47
                    && bytes[4] == 0x0D
                    && bytes[5] == 0x0A
                    && bytes[6] == 0x1A
                    && bytes[7] == 0x0A;
            case "application/pdf" -> bytes.length >= 5
                    && bytes[0] == '%'
                    && bytes[1] == 'P'
                    && bytes[2] == 'D'
                    && bytes[3] == 'F'
                    && bytes[4] == '-';
            default -> false;
        };
    }

    private static String normalizeType(String contentType) {
        if (contentType == null) {
            return "";
        }
        return contentType.toLowerCase(Locale.ROOT).split(";")[0].trim();
    }

    private static String extension(String contentType) {
        return switch (contentType) {
            case "image/png" -> ".png";
            case "application/pdf" -> ".pdf";
            default -> ".jpg";
        };
    }

    private static String sha256(byte[] bytes) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        return HexFormat.of().formatHex(digest.digest(bytes));
    }

    public record PreparedUpload(Long uploaderId, byte[] bytes, String sha256, String contentType, String originalName) {
    }

    public record UploadedFileView(Long id, String originalName, String contentType, long sizeBytes) {
    }
}

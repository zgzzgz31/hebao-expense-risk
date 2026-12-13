package com.hebao.config;

import io.minio.BucketExistsArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

@Configuration
@EnableConfigurationProperties(MinioProperties.class)
public class MinioConfig {

    private static final Logger log = LoggerFactory.getLogger(MinioConfig.class);
    private static final String DEFAULT_REGION = "us-east-1";

    @Bean
    @Primary
    public MinioClient minioClient(MinioProperties properties) {
        MinioClient client = MinioClient.builder()
                .endpoint(properties.endpoint())
                .region(DEFAULT_REGION)
                .credentials(properties.accessKey(), properties.secretKey())
                .build();
        try {
            boolean exists = client.bucketExists(BucketExistsArgs.builder().bucket(properties.bucket()).build());
            if (!exists) {
                client.makeBucket(MakeBucketArgs.builder().bucket(properties.bucket()).build());
            }
        } catch (Exception exception) {
            log.warn("启动检查 MinIO 存储桶 {} 失败，将在上传时重试初始化: {}", properties.bucket(), exception.getMessage());
        }
        return client;
    }

    /**
     * 专用于签发浏览器可直连的预签名 URL：显式绑定 region 避免容器内部反查宿主机 publicEndpoint 网络不可达。
     */
    @Bean("presignMinioClient")
    public MinioClient presignMinioClient(MinioProperties properties) {
        return MinioClient.builder()
                .endpoint(properties.effectivePublicEndpoint())
                .region(DEFAULT_REGION)
                .credentials(properties.accessKey(), properties.secretKey())
                .build();
    }
}

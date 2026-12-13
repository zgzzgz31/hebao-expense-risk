package com.hebao.recognition;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Optional;

/**
 * 按文件 SHA-256 缓存识票结果（区分 live/mock 模式），预识别或票夹识票后正式提交免重复消耗大模型 Token。
 */
@Service
public class RecognitionCacheService {

    private static final Logger log = LoggerFactory.getLogger(RecognitionCacheService.class);
    private static final String KEY_PREFIX = "recog:cache:";
    private static final Duration TTL = Duration.ofHours(24);

    private final StringRedisTemplate redis;
    private final RecognitionProperties properties;
    private final ObjectMapper objectMapper;

    public RecognitionCacheService(StringRedisTemplate redis, RecognitionProperties properties) {
        this.redis = redis;
        this.properties = properties;
        this.objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
    }

    public Optional<CachedResult> get(String sha256) {
        if (sha256 == null || sha256.isBlank()) {
            return Optional.empty();
        }
        try {
            String raw = redis.opsForValue().get(cacheKey(sha256));
            if (raw == null || raw.isBlank()) {
                return Optional.empty();
            }
            return Optional.of(objectMapper.readValue(raw, CachedResult.class));
        } catch (Exception exception) {
            log.debug("读取识票缓存失败 sha256={}: {}", sha256, exception.getMessage());
            return Optional.empty();
        }
    }

    public void put(String sha256, InvoiceExtraction extraction, String sourceMode) {
        if (sha256 == null || sha256.isBlank() || extraction == null) {
            return;
        }
        try {
            String json = objectMapper.writeValueAsString(new CachedResult(extraction, sourceMode));
            redis.opsForValue().set(cacheKey(sha256), json, TTL);
        } catch (Exception exception) {
            log.debug("写入识票缓存失败 sha256={}: {}", sha256, exception.getMessage());
        }
    }

    private String cacheKey(String sha256) {
        String envMode = properties.live() ? "live:" + properties.model() : "mock";
        return KEY_PREFIX + envMode + ":" + sha256;
    }

    public record CachedResult(InvoiceExtraction extraction, String sourceMode) {
    }
}

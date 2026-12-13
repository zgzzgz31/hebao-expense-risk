package com.hebao.config;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.index.IndexInfo;
import org.springframework.data.mongodb.core.index.IndexOperations;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/**
 * 启动时幂等确保三大 MongoDB 审计集合均具备 TTL 过期清理索引，避免非结构化审计数据无限增长。
 */
@Component
public class MongoAuditIndexConfig {

    private static final Logger log = LoggerFactory.getLogger(MongoAuditIndexConfig.class);

    private final MongoTemplate mongoTemplate;

    public MongoAuditIndexConfig(MongoTemplate mongoTemplate) {
        this.mongoTemplate = mongoTemplate;
    }

    @PostConstruct
    public void ensureTtlIndexes() {
        ensureTtlIndex("invoice_recognition", "ttl_invoice_recognition_created", Duration.ofDays(180));
        ensureTtlIndex("risk_audit_snapshot", "ttl_risk_audit_created", Duration.ofDays(180));
        ensureTtlIndex("system_audit_log", "createdAt", Duration.ofDays(365));
    }

    private void ensureTtlIndex(String collection, String indexName, Duration ttl) {
        try {
            IndexOperations ops = mongoTemplate.indexOps(collection);
            List<IndexInfo> existing = ops.getIndexInfo();
            for (IndexInfo info : existing) {
                boolean sameSingleField = info.getIndexFields().size() == 1
                        && "createdAt".equals(info.getIndexFields().get(0).getKey());
                if (sameSingleField) {
                    if (info.getExpireAfter().isPresent() && info.getExpireAfter().get().equals(ttl)) {
                        return;
                    }
                    // 存量非 TTL 同键索引先平滑移除，再重建为 TTL 索引（避免 IndexOptionsConflict 启动失败）
                    ops.dropIndex(info.getName());
                }
            }
            ops.ensureIndex(new Index()
                    .on("createdAt", Sort.Direction.DESC)
                    .named(indexName)
                    .expire(ttl));
        } catch (Exception exception) {
            log.warn("初始化 MongoDB TTL 索引失败 collection={}: {}", collection, exception.getMessage());
        }
    }
}

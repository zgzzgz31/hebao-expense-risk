package com.hebao.admin;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;
import java.util.Map;

@Document("system_audit_log")
public class SystemAuditLogDocument {

    @Id
    private String id;
    private Long operatorId;
    private String operatorName;
    private String module;
    private String action;
    private String targetKey;
    private String summary;
    private Map<String, Object> beforeSnapshot;
    private Map<String, Object> afterSnapshot;
    private String traceId;
    @Indexed(direction = org.springframework.data.mongodb.core.index.IndexDirection.DESCENDING)
    private Instant createdAt;

    public static SystemAuditLogDocument create(
            Long operatorId,
            String operatorName,
            String module,
            String action,
            String targetKey,
            String summary,
            Map<String, Object> beforeSnapshot,
            Map<String, Object> afterSnapshot,
            String traceId
    ) {
        SystemAuditLogDocument doc = new SystemAuditLogDocument();
        doc.operatorId = operatorId;
        doc.operatorName = operatorName;
        doc.module = module;
        doc.action = action;
        doc.targetKey = targetKey;
        doc.summary = summary;
        doc.beforeSnapshot = beforeSnapshot;
        doc.afterSnapshot = afterSnapshot;
        doc.traceId = traceId;
        doc.createdAt = Instant.now();
        return doc;
    }

    public String getId() {
        return id;
    }

    public Long getOperatorId() {
        return operatorId;
    }

    public String getOperatorName() {
        return operatorName;
    }

    public String getModule() {
        return module;
    }

    public String getAction() {
        return action;
    }

    public String getTargetKey() {
        return targetKey;
    }

    public String getSummary() {
        return summary;
    }

    public Map<String, Object> getBeforeSnapshot() {
        return beforeSnapshot;
    }

    public Map<String, Object> getAfterSnapshot() {
        return afterSnapshot;
    }

    public String getTraceId() {
        return traceId;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}

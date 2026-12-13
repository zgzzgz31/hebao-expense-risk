package com.hebao.claim;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.hebao.common.TraceIdFilter;
import org.slf4j.MDC;

import java.time.Instant;
import java.util.UUID;

@JsonIgnoreProperties(ignoreUnknown = true)
public record ClaimMessage(
        Long claimId,
        String event,
        String messageId,
        String traceId,
        Instant createdAt
) {

    public ClaimMessage(Long claimId, String event) {
        this(claimId, event, UUID.randomUUID().toString(), MDC.get(TraceIdFilter.MDC_KEY), Instant.now());
    }

    public static ClaimMessage of(Long claimId, String event) {
        return new ClaimMessage(claimId, event);
    }
}

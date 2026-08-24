package com.gateway.app.entity;

import java.time.Instant;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;

@Table("request_logs")
public record RequestLog(
        @Id Long id,
        Long tenantId,
        Long apiKeyId,
        String requestedModel,
        String resolvedAlias,
        int statusCode,
        double latencyMs,
        boolean cacheHit,
        String errorMessage,
        Instant createdAt,
        // Week 5: true for a 200 returned by graceful degradation (a canned
        // fallback body served because the worker pool's circuit breaker
        // was open), distinguishing it from a normal successful request
        // without string-sniffing errorMessage.
        boolean degraded) {

    public static RequestLog forInsert(
            Long tenantId,
            Long apiKeyId,
            String requestedModel,
            String resolvedAlias,
            int statusCode,
            double latencyMs,
            boolean cacheHit,
            String errorMessage,
            boolean degraded) {
        return new RequestLog(
                null,
                tenantId,
                apiKeyId,
                requestedModel,
                resolvedAlias,
                statusCode,
                latencyMs,
                cacheHit,
                errorMessage,
                Instant.now(),
                degraded);
    }
}

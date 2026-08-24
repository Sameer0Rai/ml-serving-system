package com.gateway.app.adminapi.dto;

public record UsageSummaryDto(
        Long tenantId,
        String tenantName,
        long totalRequests,
        double avgLatencyMs,
        double cacheHitRate,
        double errorRate,
        double degradedRate) {}

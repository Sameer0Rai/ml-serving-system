package com.gateway.app.entity;

import java.time.Instant;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;

@Table("api_keys")
public record ApiKey(
        @Id Long id,
        Long tenantId,
        String keyPrefix,
        String keyHash,
        Instant revokedAt,
        Instant createdAt) {}

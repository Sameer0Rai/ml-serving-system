package com.gateway.app.entity;

import java.time.Instant;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;

@Table("model_versions")
public record ModelVersion(
        @Id Long id,
        String alias,
        String family,
        String workerPool,
        String status,
        boolean isDefault,
        int weight,
        Instant createdAt) {}

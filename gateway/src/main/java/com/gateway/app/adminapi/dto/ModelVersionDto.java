package com.gateway.app.adminapi.dto;

import com.gateway.app.entity.ModelVersion;
import java.time.Instant;

public record ModelVersionDto(
        Long id,
        String alias,
        String family,
        String workerPool,
        String status,
        boolean isDefault,
        int weight,
        Instant createdAt) {
    public static ModelVersionDto from(ModelVersion modelVersion) {
        return new ModelVersionDto(
                modelVersion.id(),
                modelVersion.alias(),
                modelVersion.family(),
                modelVersion.workerPool(),
                modelVersion.status(),
                modelVersion.isDefault(),
                modelVersion.weight(),
                modelVersion.createdAt());
    }
}

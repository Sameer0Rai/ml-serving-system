package com.gateway.app.adminapi.dto;

import com.gateway.app.entity.ApiKey;
import java.time.Instant;

/** Never carries keyHash or the plaintext key -- see CreateApiKeyResponse for the one-time plaintext reveal. */
public record ApiKeyDto(Long id, Long tenantId, String keyPrefix, Instant revokedAt, Instant createdAt) {
    public static ApiKeyDto from(ApiKey apiKey) {
        return new ApiKeyDto(
                apiKey.id(), apiKey.tenantId(), apiKey.keyPrefix(), apiKey.revokedAt(), apiKey.createdAt());
    }
}

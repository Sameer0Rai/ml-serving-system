package com.gateway.app.adminapi.dto;

import com.gateway.app.entity.Tenant;
import java.time.Instant;

public record TenantDto(Long id, String name, String tier, Instant createdAt) {
    public static TenantDto from(Tenant tenant) {
        return new TenantDto(tenant.id(), tenant.name(), tenant.tier(), tenant.createdAt());
    }
}

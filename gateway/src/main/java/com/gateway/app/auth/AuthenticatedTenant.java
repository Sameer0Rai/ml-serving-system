package com.gateway.app.auth;

public record AuthenticatedTenant(Long tenantId, Long apiKeyId, String tenantName, String tier) {
    public static final String EXCHANGE_ATTRIBUTE = "authenticatedTenant";
}

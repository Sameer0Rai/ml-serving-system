package com.gateway.app.auth;

/** Cached shape of a successful API key lookup -- see ApiKeyCache. */
public record ApiKeyCacheEntry(Long tenantId, Long apiKeyId, String tenantName, String tier, String keyHash) {}

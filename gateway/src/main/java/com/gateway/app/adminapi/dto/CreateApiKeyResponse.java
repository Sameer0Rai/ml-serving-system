package com.gateway.app.adminapi.dto;

/** key is the plaintext API key -- shown exactly once, at creation; only its hash is ever stored. */
public record CreateApiKeyResponse(Long id, String key, String keyPrefix) {}

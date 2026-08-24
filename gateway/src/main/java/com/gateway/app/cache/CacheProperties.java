package com.gateway.app.cache;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "gateway.cache")
public record CacheProperties(int ttlSeconds) {}

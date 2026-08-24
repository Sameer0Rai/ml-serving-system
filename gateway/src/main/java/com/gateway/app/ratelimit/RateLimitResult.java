package com.gateway.app.ratelimit;

public record RateLimitResult(boolean allowed, double tokensRemaining, double retryAfterSeconds) {}

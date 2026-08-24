package com.gateway.app.ratelimit;

/** rpm is both the token-bucket capacity and (rpm/60) the refill rate in tokens/second. */
public record TierLimit(int rpm) {}

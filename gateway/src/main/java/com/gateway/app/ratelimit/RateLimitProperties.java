package com.gateway.app.ratelimit;

import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "gateway")
public record RateLimitProperties(Map<String, TierLimit> rateLimits) {

    public TierLimit forTier(String tier) {
        TierLimit limit = rateLimits().get(tier);
        return limit != null ? limit : rateLimits().get("free");
    }
}

package com.gateway.app.ratelimit;

import com.gateway.app.auth.AuthenticatedTenant;
import java.util.List;
import org.springframework.data.redis.core.ReactiveRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

@Service
@SuppressWarnings("rawtypes")
public class RateLimiterService {

    private final ReactiveRedisTemplate<String, String> redisTemplate;
    private final RedisScript<List> tokenBucketScript;
    private final RateLimitProperties properties;

    public RateLimiterService(
            ReactiveRedisTemplate<String, String> redisTemplate,
            RedisScript<List> tokenBucketScript,
            RateLimitProperties properties) {
        this.redisTemplate = redisTemplate;
        this.tokenBucketScript = tokenBucketScript;
        this.properties = properties;
    }

    public Mono<RateLimitResult> checkAndConsume(AuthenticatedTenant tenant) {
        TierLimit tier = properties.forTier(tenant.tier());
        String key = "ratelimit:" + tenant.tenantId();
        double refillPerSecond = tier.rpm() / 60.0;
        long nowMs = System.currentTimeMillis();

        List<String> keys = List.of(key);
        List<String> args =
                List.of(
                        String.valueOf(tier.rpm()),
                        String.valueOf(refillPerSecond),
                        String.valueOf(nowMs),
                        "1");

        return redisTemplate.execute(tokenBucketScript, keys, args).next().map(this::toResult);
    }

    @SuppressWarnings("unchecked")
    private RateLimitResult toResult(Object raw) {
        List<String> parts = (List<String>) raw;
        boolean allowed = "1".equals(parts.get(0));
        double remaining = Double.parseDouble(parts.get(1));
        double retryAfter = Double.parseDouble(parts.get(2));
        return new RateLimitResult(allowed, remaining, retryAfter);
    }
}

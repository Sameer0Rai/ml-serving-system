package com.gateway.app.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.ReactiveRedisTemplate;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * Short-TTL Redis cache for API key lookups, keyed by prefix. This was
 * always part of the plan (docs/PLAN.md, Week 2: "cached in Redis with a
 * short TTL") but wasn't built until Week 5, when it turned out to matter
 * for more than latency: ApiKeyAuthFilter's R2DBC lookup, run synchronously
 * inside a WebFilter ahead of the actual response, was found (via a
 * raw-socket capture of the wire bytes) to corrupt the chunked-encoding
 * terminator of a streaming SSE response written later in the same
 * exchange -- see choices.md for the full diagnosis. Caching the common
 * case here means a warm request to /v1/generate never touches R2DBC on
 * its request path at all, which is what actually matters for the bug;
 * the reduced Postgres load is a secondary benefit.
 */
@Service
public class ApiKeyCache {

    private static final Logger log = LoggerFactory.getLogger(ApiKeyCache.class);
    private static final Duration TTL = Duration.ofSeconds(30);

    private final ReactiveRedisTemplate<String, String> redisTemplate;
    private final ObjectMapper objectMapper;

    public ApiKeyCache(ReactiveRedisTemplate<String, String> redisTemplate, ObjectMapper objectMapper) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    public Mono<ApiKeyCacheEntry> get(String prefix) {
        return redisTemplate
                .opsForValue()
                .get(cacheKey(prefix))
                .flatMap(
                        json -> {
                            try {
                                return Mono.just(objectMapper.readValue(json, ApiKeyCacheEntry.class));
                            } catch (Exception e) {
                                log.warn("failed to deserialize cached API key entry for prefix {}", prefix, e);
                                return Mono.empty();
                            }
                        })
                // The cache is an optimization, never the source of truth: a
                // Redis outage must degrade to a miss and fall through to the
                // Postgres lookup, not fail the request. Before this, an
                // unreachable Redis took down every authenticated request even
                // though the data needed to answer them was still in Postgres.
                .onErrorResume(
                        error -> {
                            log.warn(
                                    "API key cache read failed for prefix {}, falling through to the database",
                                    prefix,
                                    error);
                            return Mono.empty();
                        });
    }

    /** Fire-and-forget: a failed cache write should never fail or slow down the request. */
    public void putAsync(String prefix, ApiKeyCacheEntry entry) {
        try {
            String json = objectMapper.writeValueAsString(entry);
            redisTemplate
                    .opsForValue()
                    .set(cacheKey(prefix), json, TTL)
                    .subscribe(
                            v -> {},
                            error -> log.warn("failed to cache API key entry for prefix {}", prefix, error));
        } catch (Exception e) {
            log.warn("failed to serialize API key entry for prefix {}", prefix, e);
        }
    }

    private String cacheKey(String prefix) {
        return "apikey:" + prefix;
    }
}

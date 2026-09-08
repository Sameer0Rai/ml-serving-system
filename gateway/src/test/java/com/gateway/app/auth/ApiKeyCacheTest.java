package com.gateway.app.auth;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.ReactiveRedisTemplate;
import org.springframework.data.redis.core.ReactiveValueOperations;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/**
 * The API-key cache is an optimization sitting in front of Postgres, never the source of truth.
 * These tests pin down that a Redis problem degrades to a cache miss -- so the request falls through
 * to the database and still succeeds -- rather than failing the request outright. Before this,
 * an unreachable Redis took down every authenticated request even though everything needed to
 * answer them was still sitting in Postgres.
 */
class ApiKeyCacheTest {

    private static final String PREFIX = "gw_demo_5f8a";

    private ReactiveRedisTemplate<String, String> redisTemplate;
    private ReactiveValueOperations<String, String> valueOps;
    private ApiKeyCache cache;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        redisTemplate = mock(ReactiveRedisTemplate.class);
        valueOps = mock(ReactiveValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        cache = new ApiKeyCache(redisTemplate, new ObjectMapper());
    }

    @Test
    void redisOutageDegradesToACacheMissInsteadOfFailingTheRequest() {
        when(valueOps.get(anyString()))
                .thenReturn(Mono.error(new RedisConnectionFailureException("redis unreachable")));

        // Completes empty: the caller reads that as a miss and queries Postgres.
        StepVerifier.create(cache.get(PREFIX)).verifyComplete();
    }

    @Test
    void unparseableCachedEntryAlsoDegradesToAMiss() {
        when(valueOps.get(anyString())).thenReturn(Mono.just("not json at all"));

        StepVerifier.create(cache.get(PREFIX)).verifyComplete();
    }

    @Test
    void aCachedEntryIsReturnedWhenRedisIsHealthy() throws Exception {
        ApiKeyCacheEntry entry = new ApiKeyCacheEntry(10L, 1L, "acme-demo", "pro", "hash");
        when(valueOps.get(anyString())).thenReturn(Mono.just(new ObjectMapper().writeValueAsString(entry)));

        StepVerifier.create(cache.get(PREFIX)).expectNext(entry).verifyComplete();
    }
}

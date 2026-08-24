package com.gateway.app.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gateway.app.auth.AuthenticatedTenant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.ReactiveRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

/**
 * Real/embedded Redis was flagged as needed for this class in an earlier
 * session note -- reconsidered, same as MeteringServiceTest: the token
 * bucket's actual math lives entirely in token_bucket.lua, already verified
 * live under real concurrency in Week 3 (see choices.md -- a ~70-request
 * burst against a 60rpm key let exactly 64 through). What's left to verify
 * here is RateLimiterService's own glue code -- does it build the right
 * Redis key and Lua args, and parse the script's result correctly -- which
 * is a legitimate, precise unit-test boundary via a mocked
 * ReactiveRedisTemplate, the same "mock the boundary, verify our own logic"
 * approach used throughout this test suite.
 */
@SuppressWarnings({"unchecked", "rawtypes"})
class RateLimiterServiceTest {

    private ReactiveRedisTemplate<String, String> redisTemplate;
    private RedisScript<List> tokenBucketScript;
    private RateLimiterService service;

    @BeforeEach
    void setUp() {
        redisTemplate = mock(ReactiveRedisTemplate.class);
        tokenBucketScript = mock(RedisScript.class);
        RateLimitProperties properties =
                new RateLimitProperties(Map.of("free", new TierLimit(60), "pro", new TierLimit(120000)));
        service = new RateLimiterService(redisTemplate, tokenBucketScript, properties);
    }

    @Test
    void allowedResultIsParsedFromTheScriptsRawReply() {
        when(redisTemplate.execute(any(), anyList(), anyList())).thenReturn(Flux.just(List.of("1", "45.0", "0.0")));

        AuthenticatedTenant tenant = new AuthenticatedTenant(1L, 1L, "acme", "pro");

        StepVerifier.create(service.checkAndConsume(tenant))
                .expectNext(new RateLimitResult(true, 45.0, 0.0))
                .verifyComplete();
    }

    @Test
    void rejectedResultCarriesRetryAfterFromTheScript() {
        when(redisTemplate.execute(any(), anyList(), anyList())).thenReturn(Flux.just(List.of("0", "0.0", "5.5")));

        AuthenticatedTenant tenant = new AuthenticatedTenant(1L, 1L, "acme", "free");

        StepVerifier.create(service.checkAndConsume(tenant))
                .expectNext(new RateLimitResult(false, 0.0, 5.5))
                .verifyComplete();
    }

    @Test
    void redisKeyIsScopedToTheTenantIdNotTheTenantName() {
        when(redisTemplate.execute(any(), anyList(), anyList())).thenReturn(Flux.just(List.of("1", "1.0", "0.0")));
        ArgumentCaptor<List> keysCaptor = ArgumentCaptor.forClass(List.class);

        AuthenticatedTenant tenant = new AuthenticatedTenant(42L, 1L, "acme", "pro");
        service.checkAndConsume(tenant).block();

        verify(redisTemplate).execute(any(), keysCaptor.capture(), anyList());
        assertThat(keysCaptor.getValue()).containsExactly("ratelimit:42");
    }

    @Test
    void argsCarryTheTiersCapacityAndTheDerivedRefillRate() {
        when(redisTemplate.execute(any(), anyList(), anyList())).thenReturn(Flux.just(List.of("1", "1.0", "0.0")));
        ArgumentCaptor<List> argsCaptor = ArgumentCaptor.forClass(List.class);

        AuthenticatedTenant tenant = new AuthenticatedTenant(1L, 1L, "acme", "free");
        long before = System.currentTimeMillis();
        service.checkAndConsume(tenant).block();
        long after = System.currentTimeMillis();

        verify(redisTemplate).execute(any(), anyList(), argsCaptor.capture());
        List<String> args = argsCaptor.getValue();
        assertThat(args.get(0)).isEqualTo("60"); // free tier's rpm == bucket capacity
        assertThat(Double.parseDouble(args.get(1))).isEqualTo(1.0); // 60 rpm / 60 = 1 token/sec
        long sentTimeMs = Long.parseLong(args.get(2));
        assertThat(sentTimeMs).isBetween(before, after);
        assertThat(args.get(3)).isEqualTo("1"); // requesting exactly 1 token
    }

    @Test
    void unrecognizedTierFallsBackToFreesLimit() {
        when(redisTemplate.execute(any(), anyList(), anyList())).thenReturn(Flux.just(List.of("1", "1.0", "0.0")));
        ArgumentCaptor<List> argsCaptor = ArgumentCaptor.forClass(List.class);

        AuthenticatedTenant tenant = new AuthenticatedTenant(1L, 1L, "acme", "enterprise-typo");
        service.checkAndConsume(tenant).block();

        verify(redisTemplate).execute(any(), anyList(), argsCaptor.capture());
        assertThat(argsCaptor.getValue().get(0)).isEqualTo("60"); // free tier's rpm
    }
}

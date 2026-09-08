package com.gateway.app.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gateway.app.entity.ApiKey;
import com.gateway.app.entity.Tenant;
import com.gateway.app.repository.ApiKeyRepository;
import com.gateway.app.repository.TenantRepository;
import java.net.ConnectException;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/**
 * Regression coverage for the bug fixed in choices.md ("RESOLVED: the SSE
 * terminating-chunk bug..."): chain.filter(exchange) returns Mono<Void>,
 * which never emits onNext even on success, so a trailing switchIfEmpty
 * chained after it used to fire unconditionally -- re-invoking
 * unauthorized() against an already-committed response on every single
 * authenticated request. The "does NOT call unauthorized() after a
 * successful chain" tests below exist specifically to catch that class of
 * regression if the composition is ever rewritten carelessly.
 */
class ApiKeyAuthFilterTest {

    private static final String VALID_KEY = "gw_demo_5f8a3c1e9b2d4f60a17c8e93b5d2f401";
    private static final String PREFIX = VALID_KEY.substring(0, 12);

    private ApiKeyRepository apiKeyRepository;
    private TenantRepository tenantRepository;
    private ApiKeyCache apiKeyCache;
    private ApiKeyAuthFilter filter;

    @BeforeEach
    void setUp() {
        apiKeyRepository = mock(ApiKeyRepository.class);
        tenantRepository = mock(TenantRepository.class);
        apiKeyCache = mock(ApiKeyCache.class);
        filter = new ApiKeyAuthFilter(apiKeyRepository, tenantRepository, apiKeyCache, new ObjectMapper());
    }

    @Test
    void nonV1PathBypassesAuthEntirely() {
        ServerWebExchange exchange =
                MockServerWebExchange.from(MockServerHttpRequest.get("/status").build());
        AtomicBoolean chainCalled = new AtomicBoolean(false);
        WebFilterChain chain = ex -> {
            chainCalled.set(true);
            return Mono.empty();
        };

        StepVerifier.create(filter.filter(exchange, chain)).verifyComplete();

        assertThat(chainCalled).isTrue();
        verifyNoInteractions(apiKeyRepository, apiKeyCache);
    }

    @Test
    void missingAuthorizationHeaderRejectsWithoutCallingChain() {
        ServerWebExchange exchange =
                MockServerWebExchange.from(MockServerHttpRequest.post("/v1/predict").build());
        AtomicBoolean chainCalled = new AtomicBoolean(false);
        WebFilterChain chain = ex -> {
            chainCalled.set(true);
            return Mono.empty();
        };

        StepVerifier.create(filter.filter(exchange, chain)).verifyComplete();

        assertThat(chainCalled).isFalse();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void invalidKeyRejectsWithoutCallingChain() {
        when(apiKeyCache.get(anyString())).thenReturn(Mono.empty());
        when(apiKeyRepository.findByKeyPrefix(PREFIX)).thenReturn(Flux.empty());

        ServerWebExchange exchange =
                MockServerWebExchange.from(
                        MockServerHttpRequest.post("/v1/predict")
                                .header("Authorization", "Bearer " + VALID_KEY)
                                .build());
        AtomicBoolean chainCalled = new AtomicBoolean(false);
        WebFilterChain chain = ex -> {
            chainCalled.set(true);
            return Mono.empty();
        };

        StepVerifier.create(filter.filter(exchange, chain)).verifyComplete();

        assertThat(chainCalled).isFalse();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void revokedKeyRejectsEvenWithMatchingHash() {
        when(apiKeyCache.get(anyString())).thenReturn(Mono.empty());
        ApiKey revoked =
                new ApiKey(1L, 10L, PREFIX, ApiKeyHasher.sha256Hex(VALID_KEY), Instant.now(), Instant.now());
        when(apiKeyRepository.findByKeyPrefix(PREFIX)).thenReturn(Flux.just(revoked));

        ServerWebExchange exchange =
                MockServerWebExchange.from(
                        MockServerHttpRequest.post("/v1/predict")
                                .header("Authorization", "Bearer " + VALID_KEY)
                                .build());
        AtomicBoolean chainCalled = new AtomicBoolean(false);
        WebFilterChain chain = ex -> {
            chainCalled.set(true);
            return Mono.empty();
        };

        StepVerifier.create(filter.filter(exchange, chain)).verifyComplete();

        assertThat(chainCalled).isFalse();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void validCachedKeyCallsChainAndDoesNotOverwriteAnAlreadyCommittedResponse() {
        ApiKeyCacheEntry cached =
                new ApiKeyCacheEntry(10L, 1L, "acme-demo", "pro", ApiKeyHasher.sha256Hex(VALID_KEY));
        when(apiKeyCache.get(PREFIX)).thenReturn(Mono.just(cached));
        // switchIfEmpty's fallback (lookupAndCache) is constructed eagerly
        // as a plain Java method call regardless of whether the cache Mono
        // above is empty, so this must be stubbed even on a cache hit --
        // even though, per the assertion below, its result is never
        // subscribed to (tenantRepository is never reached).
        when(apiKeyRepository.findByKeyPrefix(PREFIX)).thenReturn(Flux.empty());

        ServerWebExchange exchange =
                MockServerWebExchange.from(
                        MockServerHttpRequest.post("/v1/predict")
                                .header("Authorization", "Bearer " + VALID_KEY)
                                .build());
        AtomicBoolean chainCalled = new AtomicBoolean(false);
        // Mirrors a real downstream chain: writes a real 200 response, then
        // completes with Mono<Void> (no onNext) -- exactly the shape that
        // used to trip the switchIfEmpty bug.
        WebFilterChain chain =
                ex -> {
                    chainCalled.set(true);
                    ex.getResponse().setStatusCode(HttpStatus.OK);
                    return ex.getResponse().setComplete();
                };

        StepVerifier.create(filter.filter(exchange, chain)).verifyComplete();

        assertThat(chainCalled).isTrue();
        AuthenticatedTenant authenticatedTenant = exchange.getAttribute(AuthenticatedTenant.EXCHANGE_ATTRIBUTE);
        assertThat(authenticatedTenant).isEqualTo(new AuthenticatedTenant(10L, 1L, "acme-demo", "pro"));
        // The regression this guards against: unauthorized() re-invoked
        // after a successful chain, stomping the real 200 with a 401.
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.OK);
        verifyNoInteractions(tenantRepository);
    }

    @Test
    void cacheMissFallsThroughToRepositoryAndPopulatesCache() {
        when(apiKeyCache.get(PREFIX)).thenReturn(Mono.empty());
        ApiKey apiKey = new ApiKey(1L, 10L, PREFIX, ApiKeyHasher.sha256Hex(VALID_KEY), null, Instant.now());
        when(apiKeyRepository.findByKeyPrefix(PREFIX)).thenReturn(Flux.just(apiKey));
        when(tenantRepository.findById(10L))
                .thenReturn(Mono.just(new Tenant(10L, "acme-demo", "pro", Instant.now())));

        ServerWebExchange exchange =
                MockServerWebExchange.from(
                        MockServerHttpRequest.post("/v1/predict")
                                .header("Authorization", "Bearer " + VALID_KEY)
                                .build());
        AtomicBoolean chainCalled = new AtomicBoolean(false);
        WebFilterChain chain =
                ex -> {
                    chainCalled.set(true);
                    return Mono.empty();
                };

        StepVerifier.create(filter.filter(exchange, chain)).verifyComplete();

        assertThat(chainCalled).isTrue();
        assertThat(exchange.getResponse().getStatusCode()).isNull(); // never touched by unauthorized()
        verify(apiKeyCache).putAsync(anyString(), any(ApiKeyCacheEntry.class));
    }

    /**
     * When the Supabase project backing this deployment was deleted, every /v1 request -- including
     * one carrying a deliberately invalid key, which should have been a 401 -- returned an identical
     * opaque 500. A dependency being down is not an internal error, and reporting it as one made an
     * infrastructure outage indistinguishable from a bug in the request path.
     */
    @Test
    void datastoreOutageReportsServiceUnavailableRatherThanAnOpaqueInternalError() {
        when(apiKeyCache.get(anyString())).thenReturn(Mono.empty());
        when(apiKeyRepository.findByKeyPrefix(PREFIX))
                .thenReturn(Flux.error(new DataAccessResourceFailureException("cannot connect to postgres")));

        ServerWebExchange exchange =
                MockServerWebExchange.from(
                        MockServerHttpRequest.post("/v1/predict")
                                .header("Authorization", "Bearer " + VALID_KEY)
                                .build());
        AtomicBoolean chainCalled = new AtomicBoolean(false);
        WebFilterChain chain = ex -> {
            chainCalled.set(true);
            return Mono.empty();
        };

        StepVerifier.create(filter.filter(exchange, chain)).verifyComplete();

        assertThat(chainCalled).isFalse();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }

    /**
     * The other half of the contract: only recognised dependency failures become a 503. A genuine
     * bug must still surface as an error rather than being laundered into a plausible-sounding
     * "the database is down".
     */
    @Test
    void aGenuineBugIsNotDisguisedAsADependencyOutage() {
        when(apiKeyCache.get(anyString())).thenReturn(Mono.empty());
        when(apiKeyRepository.findByKeyPrefix(PREFIX))
                .thenReturn(Flux.error(new IllegalStateException("boom")));

        ServerWebExchange exchange =
                MockServerWebExchange.from(
                        MockServerHttpRequest.post("/v1/predict")
                                .header("Authorization", "Bearer " + VALID_KEY)
                                .build());
        WebFilterChain chain = ex -> Mono.empty();

        StepVerifier.create(filter.filter(exchange, chain))
                .verifyErrorSatisfies(
                        error -> assertThat(error).isInstanceOf(IllegalStateException.class));

        assertThat(exchange.getResponse().getStatusCode()).isNotEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }

    @Test
    void dependencyFailureIsDetectedThroughTheCauseChain() {
        assertThat(
                        ApiKeyAuthFilter.isDependencyFailure(
                                new RuntimeException("wrapped", new ConnectException("connection refused"))))
                .isTrue();
        assertThat(ApiKeyAuthFilter.isDependencyFailure(new IllegalArgumentException("plain bug")))
                .isFalse();
    }
}

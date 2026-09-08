package com.gateway.app.auth;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gateway.app.repository.ApiKeyRepository;
import com.gateway.app.repository.TenantRepository;
import io.r2dbc.spi.R2dbcException;
import java.net.ConnectException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.buffer.DataBufferFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * Authenticates every /v1/** request against the api_keys table. Keys are
 * never stored in plaintext: the presented key is hashed and compared
 * against key_hash after a fast, indexed lookup on key_prefix narrows the
 * candidate rows (usually to one).
 *
 * Checks ApiKeyCache (Redis) first; only a cache miss falls through to the
 * R2DBC lookup below, which then populates the cache for next time. This
 * isn't just a latency optimization -- see ApiKeyCache's Javadoc for why a
 * warm cache also matters for the correctness of streaming (SSE) responses.
 */
@Component
@Order(10)
public class ApiKeyAuthFilter implements WebFilter {

    private static final Logger log = LoggerFactory.getLogger(ApiKeyAuthFilter.class);

    private static final int PREFIX_LENGTH = 12;
    private static final String BEARER_PREFIX = "Bearer ";

    private final ApiKeyRepository apiKeyRepository;
    private final TenantRepository tenantRepository;
    private final ApiKeyCache apiKeyCache;
    private final ObjectMapper objectMapper;

    public ApiKeyAuthFilter(
            ApiKeyRepository apiKeyRepository,
            TenantRepository tenantRepository,
            ApiKeyCache apiKeyCache,
            ObjectMapper objectMapper) {
        this.apiKeyRepository = apiKeyRepository;
        this.tenantRepository = tenantRepository;
        this.apiKeyCache = apiKeyCache;
        this.objectMapper = objectMapper;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String path = exchange.getRequest().getPath().value();
        if (!path.startsWith("/v1/")) {
            return chain.filter(exchange);
        }

        String presentedKey = extractBearerToken(
                exchange.getRequest().getHeaders().getFirst(HttpHeaders.AUTHORIZATION));
        if (presentedKey == null || presentedKey.length() < PREFIX_LENGTH) {
            return unauthorized(exchange, "missing or malformed Authorization header");
        }

        String prefix = presentedKey.substring(0, PREFIX_LENGTH);
        String presentedHash = ApiKeyHasher.sha256Hex(presentedKey);

        // Resolve to Optional.empty()/Optional.of(tenant) *before* branching
        // into chain.filter(exchange), rather than chaining a trailing
        // switchIfEmpty(...) after it. chain.filter(exchange) returns
        // Mono<Void>, which never emits an onNext value even when the
        // downstream request succeeds -- a switchIfEmpty attached after a
        // flatMap that returns it would fire unconditionally on every
        // request, re-invoking unauthorized() against an already-committed
        // response. That corrupted both plain responses (a logged, harmless
        // "response already committed" exception) and SSE streams (a
        // genuinely missing terminating chunk, since the errant second
        // write raced the real stream's tail write). See choices.md.
        return apiKeyCache
                .get(prefix)
                .filter(cached -> ApiKeyHasher.matches(presentedHash, cached.keyHash()))
                .map(
                        cached ->
                                new AuthenticatedTenant(
                                        cached.tenantId(), cached.apiKeyId(), cached.tenantName(), cached.tier()))
                .switchIfEmpty(lookupAndCache(prefix, presentedHash))
                .map(Optional::of)
                .defaultIfEmpty(Optional.empty())
                .flatMap(
                        maybeAuthenticated -> {
                            if (maybeAuthenticated.isEmpty()) {
                                return unauthorized(exchange, "invalid API key");
                            }
                            exchange.getAttributes()
                                    .put(AuthenticatedTenant.EXCHANGE_ATTRIBUTE, maybeAuthenticated.get());
                            return chain.filter(exchange);
                        })
                // An unreachable datastore is not an "internal server error":
                // the request was well-formed and the service is running, it
                // just cannot answer right now. Reporting 500 made a dependency
                // outage indistinguishable from a bug -- every /v1 request,
                // including one carrying a deliberately invalid key, returned an
                // identical opaque 500 with nothing to act on. 503 plus a named
                // dependency says which half of the system to go and look at.
                //
                // Guarded on isCommitted() because /v1/generate streams: once
                // the SSE response has started, writing a status line would
                // corrupt the stream, so a late failure is left to propagate to
                // the default handler exactly as before. Non-dependency errors
                // are rethrown untouched so a genuine bug still surfaces as 500.
                .onErrorResume(
                        error -> isDependencyFailure(error) && !exchange.getResponse().isCommitted(),
                        error -> {
                            log.error("API key lookup failed: datastore unreachable", error);
                            return serviceUnavailable(
                                    exchange,
                                    "authentication datastore unavailable -- the gateway is running but cannot"
                                            + " reach Postgres, so it cannot verify API keys");
                        });
    }

    /**
     * Whether a failure is "a dependency is down" rather than "this code is wrong". Spring wraps
     * both R2DBC and Redis failures in DataAccessException, but a raw driver or socket exception can
     * escape before that wrapping happens, so the whole cause chain is inspected. Anything not
     * recognised here is deliberately left to propagate as a 500 -- masking a NullPointerException
     * as a dependency outage would hide a real bug behind a plausible-looking excuse.
     */
    static boolean isDependencyFailure(Throwable error) {
        for (Throwable t = error; t != null && t != t.getCause(); t = t.getCause()) {
            if (t instanceof DataAccessException
                    || t instanceof R2dbcException
                    || t instanceof ConnectException
                    || t instanceof TimeoutException) {
                return true;
            }
        }
        return false;
    }

    private Mono<AuthenticatedTenant> lookupAndCache(String prefix, String presentedHash) {
        return apiKeyRepository
                .findByKeyPrefix(prefix)
                .filter(apiKey -> apiKey.revokedAt() == null)
                .filter(apiKey -> ApiKeyHasher.matches(presentedHash, apiKey.keyHash()))
                .next()
                .flatMap(
                        apiKey ->
                                tenantRepository
                                        .findById(apiKey.tenantId())
                                        .map(
                                                tenant -> {
                                                    apiKeyCache.putAsync(
                                                            prefix,
                                                            new ApiKeyCacheEntry(
                                                                    tenant.id(),
                                                                    apiKey.id(),
                                                                    tenant.name(),
                                                                    tenant.tier(),
                                                                    apiKey.keyHash()));
                                                    return new AuthenticatedTenant(
                                                            tenant.id(), apiKey.id(), tenant.name(), tenant.tier());
                                                }));
    }

    private String extractBearerToken(String authHeader) {
        if (authHeader == null || !authHeader.startsWith(BEARER_PREFIX)) {
            return null;
        }
        return authHeader.substring(BEARER_PREFIX.length()).trim();
    }

    private Mono<Void> unauthorized(ServerWebExchange exchange, String message) {
        return writeError(exchange, HttpStatus.UNAUTHORIZED, message);
    }

    private Mono<Void> serviceUnavailable(ServerWebExchange exchange, String message) {
        return writeError(exchange, HttpStatus.SERVICE_UNAVAILABLE, message);
    }

    private Mono<Void> writeError(ServerWebExchange exchange, HttpStatus status, String message) {
        exchange.getResponse().setStatusCode(status);
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
        byte[] body;
        try {
            body = objectMapper.writeValueAsBytes(Map.of("error", message));
        } catch (JsonProcessingException e) {
            body = ("{\"error\":\"" + message + "\"}").getBytes(StandardCharsets.UTF_8);
        }
        DataBufferFactory bufferFactory = exchange.getResponse().bufferFactory();
        return exchange.getResponse().writeWith(Mono.just(bufferFactory.wrap(body)));
    }
}

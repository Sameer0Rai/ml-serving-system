package com.gateway.app.auth;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gateway.app.repository.ApiKeyRepository;
import com.gateway.app.repository.TenantRepository;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.buffer.DataBufferFactory;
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
                        });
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
        exchange.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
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

package com.gateway.app.ratelimit;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gateway.app.auth.AuthenticatedTenant;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.buffer.DataBufferFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * Runs after ApiKeyAuthFilter (see @Order there) so a tenant is already
 * resolved on the exchange. Applies the tenant's tier token bucket
 * atomically via a Redis Lua script (RateLimiterService) -- the whole
 * reason it's a script rather than a GET-then-SET from here is explained
 * in scripts/token_bucket.lua.
 */
@Component
@Order(20)
public class RateLimitFilter implements WebFilter {

    private final RateLimiterService rateLimiterService;
    private final ObjectMapper objectMapper;
    private final MeterRegistry meterRegistry;

    public RateLimitFilter(
            RateLimiterService rateLimiterService, ObjectMapper objectMapper, MeterRegistry meterRegistry) {
        this.rateLimiterService = rateLimiterService;
        this.objectMapper = objectMapper;
        this.meterRegistry = meterRegistry;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String path = exchange.getRequest().getPath().value();
        if (!path.startsWith("/v1/")) {
            return chain.filter(exchange);
        }

        AuthenticatedTenant tenant = exchange.getAttribute(AuthenticatedTenant.EXCHANGE_ATTRIBUTE);
        if (tenant == null) {
            // ApiKeyAuthFilter (order 10) already rejected unauthenticated
            // requests before this filter runs; nothing to rate-limit here.
            return chain.filter(exchange);
        }

        return rateLimiterService
                .checkAndConsume(tenant)
                .flatMap(
                        result -> {
                            if (result.allowed()) {
                                return chain.filter(exchange);
                            }
                            meterRegistry
                                    .counter("gateway.ratelimit.rejections", "tier", tenant.tier())
                                    .increment();
                            return tooManyRequests(exchange, result.retryAfterSeconds());
                        });
    }

    private Mono<Void> tooManyRequests(ServerWebExchange exchange, double retryAfterSeconds) {
        long retryAfterWholeSeconds = Math.max(1, (long) Math.ceil(retryAfterSeconds));
        exchange.getResponse().setStatusCode(HttpStatus.TOO_MANY_REQUESTS);
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
        exchange.getResponse().getHeaders().set("Retry-After", String.valueOf(retryAfterWholeSeconds));
        byte[] body;
        try {
            body =
                    objectMapper.writeValueAsBytes(
                            Map.of(
                                    "error", "rate limit exceeded",
                                    "retry_after_seconds", retryAfterWholeSeconds));
        } catch (JsonProcessingException e) {
            body = "{\"error\":\"rate limit exceeded\"}".getBytes(StandardCharsets.UTF_8);
        }
        DataBufferFactory bufferFactory = exchange.getResponse().bufferFactory();
        return exchange.getResponse().writeWith(Mono.just(bufferFactory.wrap(body)));
    }
}

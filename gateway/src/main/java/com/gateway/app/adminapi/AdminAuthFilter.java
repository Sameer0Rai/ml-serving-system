package com.gateway.app.adminapi;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * HTTP Basic auth for the admin API (/api/admin/**), separate from tenant
 * API keys -- ApiKeyAuthFilter/RateLimitFilter only apply to /v1/**, an
 * operator managing tenants/keys/models is a different kind of caller
 * from a tenant calling the serving API. Dev-only: a single username/
 * password pair from config (gateway.admin.*), plaintext in
 * application.yml -- appropriate for this project's local/demo scope,
 * not a real deployment's credential story. See choices.md.
 */
@Component
@Order(15)
public class AdminAuthFilter implements WebFilter {

    private static final String BASIC_PREFIX = "Basic ";

    private final AdminProperties properties;

    public AdminAuthFilter(AdminProperties properties) {
        this.properties = properties;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String path = exchange.getRequest().getPath().value();
        if (!path.startsWith("/api/admin/")) {
            return chain.filter(exchange);
        }

        if (isAuthorized(exchange.getRequest().getHeaders().getFirst(HttpHeaders.AUTHORIZATION))) {
            return chain.filter(exchange);
        }

        exchange.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
        exchange.getResponse().getHeaders().set(HttpHeaders.WWW_AUTHENTICATE, "Basic realm=\"admin\"");
        return exchange.getResponse().setComplete();
    }

    private boolean isAuthorized(String header) {
        if (header == null || !header.startsWith(BASIC_PREFIX)) {
            return false;
        }
        try {
            String decoded =
                    new String(
                            Base64.getDecoder().decode(header.substring(BASIC_PREFIX.length())),
                            StandardCharsets.UTF_8);
            int colon = decoded.indexOf(':');
            if (colon < 0) {
                return false;
            }
            String username = decoded.substring(0, colon);
            String password = decoded.substring(colon + 1);
            return username.equals(properties.username()) && password.equals(properties.password());
        } catch (IllegalArgumentException malformedBase64) {
            return false;
        }
    }
}

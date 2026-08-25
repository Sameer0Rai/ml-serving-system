package com.gateway.app.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.reactive.CorsWebFilter;
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource;

/**
 * Allows browser clients to call the gateway cross-origin.
 *
 * /api/admin/** is scoped to the admin-ui dev server origin, with
 * credentials, since it's the tenant-management console.
 *
 * /v1/predict and /v1/generate are scoped to any origin, without
 * credentials: they're public-demo-key-gated endpoints (the seeded demo
 * key is intentionally public, per README) meant to be called from the
 * public product demo page, not a same-origin app.
 *
 * /status is scoped to any origin too, GET only: the public demo page
 * pings it on load to pre-warm a sleeping free-tier instance before the
 * visitor reaches the first interactive step, and that ping needs to
 * clear CORS the same as the POST endpoints do.
 *
 * Ordered ahead of ApiKeyAuthFilter (@Order(10)) / AdminAuthFilter
 * (@Order(15)) deliberately: a browser's CORS preflight (OPTIONS) carries
 * no Authorization header, so if either auth filter ran first it would
 * reject every preflight with 401 before CorsWebFilter ever got a chance
 * to answer it -- CorsWebFilter handles OPTIONS preflights itself and
 * must run before any auth check.
 */
@Configuration
public class GatewayCorsConfig {

    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE)
    public CorsWebFilter gatewayCorsWebFilter() {
        CorsConfiguration adminConfig = new CorsConfiguration();
        adminConfig.addAllowedOriginPattern("http://localhost:*");
        adminConfig.addAllowedMethod("*");
        adminConfig.addAllowedHeader("*");
        adminConfig.setAllowCredentials(true);

        CorsConfiguration demoConfig = new CorsConfiguration();
        demoConfig.addAllowedOriginPattern("*");
        demoConfig.addAllowedMethod("POST");
        demoConfig.addAllowedHeader("*");
        demoConfig.setAllowCredentials(false);

        CorsConfiguration statusConfig = new CorsConfiguration();
        statusConfig.addAllowedOriginPattern("*");
        statusConfig.addAllowedMethod("GET");
        statusConfig.addAllowedHeader("*");
        statusConfig.setAllowCredentials(false);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/admin/**", adminConfig);
        source.registerCorsConfiguration("/v1/predict", demoConfig);
        source.registerCorsConfiguration("/v1/generate", demoConfig);
        source.registerCorsConfiguration("/status", statusConfig);
        return new CorsWebFilter(source);
    }
}

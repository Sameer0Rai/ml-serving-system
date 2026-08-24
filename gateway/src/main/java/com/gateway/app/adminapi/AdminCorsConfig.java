package com.gateway.app.adminapi;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.reactive.CorsWebFilter;
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource;

/**
 * Allows the admin-ui dev server (Vite's default port) to call
 * /api/admin/** cross-origin. Scoped to that path only -- /v1/** (the
 * tenant-facing API) has no browser client in this project and doesn't
 * need CORS.
 *
 * Ordered ahead of AdminAuthFilter (@Order(15)) deliberately: a browser's
 * CORS preflight (OPTIONS) carries no Authorization header, so if
 * AdminAuthFilter ran first it would reject every preflight with 401
 * before CorsWebFilter ever got a chance to answer it -- CorsWebFilter
 * handles OPTIONS preflights itself and must run before any auth check.
 */
@Configuration
public class AdminCorsConfig {

    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE)
    public CorsWebFilter adminCorsWebFilter() {
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.addAllowedOriginPattern("http://localhost:*");
        configuration.addAllowedMethod("*");
        configuration.addAllowedHeader("*");
        configuration.setAllowCredentials(true);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/admin/**", configuration);
        return new CorsWebFilter(source);
    }
}

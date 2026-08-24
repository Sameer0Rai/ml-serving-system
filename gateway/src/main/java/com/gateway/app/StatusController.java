package com.gateway.app;

import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

/**
 * Placeholder endpoint for the Week 1 skeleton. Real routing to worker pools,
 * API-key auth, rate limiting, and the model registry land in Week 2+
 * (see docs/PLAN.md) — this only proves the WebFlux app boots and responds.
 */
@RestController
public class StatusController {

    @GetMapping("/status")
    public Mono<Map<String, String>> status() {
        return Mono.just(Map.of("status", "ok", "service", "ml-gateway"));
    }
}

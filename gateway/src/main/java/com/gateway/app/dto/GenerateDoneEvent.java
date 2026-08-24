package com.gateway.app.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

/** Mirrors workers/slow-path/app/schemas.py:GenerateDoneEvent, plus a gateway-only "degraded" flag. */
public record GenerateDoneEvent(
        boolean done,
        @JsonProperty("model_version") String modelVersion,
        @JsonProperty("latency_ms") double latencyMs,
        @JsonProperty("tokens_generated") int tokensGenerated,
        boolean degraded) {}

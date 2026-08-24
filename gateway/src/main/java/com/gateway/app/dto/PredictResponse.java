package com.gateway.app.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

public record PredictResponse(
        @JsonProperty("model_version") String modelVersion,
        List<ClassifyResultDto> results,
        @JsonProperty("worker_model_version") String workerModelVersion,
        @JsonProperty("worker_latency_ms") double workerLatencyMs,
        @JsonProperty("gateway_latency_ms") double gatewayLatencyMs,
        @JsonProperty("cache_hit") boolean cacheHit) {}

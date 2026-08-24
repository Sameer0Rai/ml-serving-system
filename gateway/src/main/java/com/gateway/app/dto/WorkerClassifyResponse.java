package com.gateway.app.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/** Mirrors workers/fast-path/app/schemas.py:ClassifyResponse. */
public record WorkerClassifyResponse(
        List<ClassifyResultDto> results,
        @JsonProperty("model_version") String modelVersion,
        @JsonProperty("latency_ms") double latencyMs) {}

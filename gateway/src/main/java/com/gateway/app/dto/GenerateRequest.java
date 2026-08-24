package com.gateway.app.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

public record GenerateRequest(
        String model,
        String prompt,
        @JsonProperty("max_tokens") Integer maxTokens,
        Double temperature) {

    private static final int DEFAULT_MAX_TOKENS = 128;
    private static final double DEFAULT_TEMPERATURE = 0.7;

    public int maxTokensOrDefault() {
        return maxTokens != null ? maxTokens : DEFAULT_MAX_TOKENS;
    }

    public double temperatureOrDefault() {
        return temperature != null ? temperature : DEFAULT_TEMPERATURE;
    }
}

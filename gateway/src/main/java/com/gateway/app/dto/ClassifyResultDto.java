package com.gateway.app.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

public record ClassifyResultDto(
        String label, @JsonProperty("label_id") int labelId, double score) {}

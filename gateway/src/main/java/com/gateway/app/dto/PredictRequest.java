package com.gateway.app.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import java.util.List;

public record PredictRequest(
        @NotBlank String model, @NotEmpty List<@NotBlank String> texts) {}

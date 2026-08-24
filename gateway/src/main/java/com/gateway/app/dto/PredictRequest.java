package com.gateway.app.dto;

import java.util.List;

public record PredictRequest(String model, List<String> texts) {}

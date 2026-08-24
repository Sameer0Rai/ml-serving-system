package com.gateway.app.cache;

import com.gateway.app.dto.ClassifyResultDto;
import java.util.List;

/** JSON-serialized as the Redis value for a response-cache entry. */
public record CachedPrediction(
        String resolvedAlias, List<ClassifyResultDto> results, String workerModelVersion) {}

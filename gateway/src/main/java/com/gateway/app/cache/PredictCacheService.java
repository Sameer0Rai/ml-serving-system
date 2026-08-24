package com.gateway.app.cache;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.ReactiveRedisTemplate;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

@Service
public class PredictCacheService {

    private static final Logger log = LoggerFactory.getLogger(PredictCacheService.class);

    private final ReactiveRedisTemplate<String, String> redisTemplate;
    private final ObjectMapper objectMapper;
    private final CacheProperties properties;

    public PredictCacheService(
            ReactiveRedisTemplate<String, String> redisTemplate,
            ObjectMapper objectMapper,
            CacheProperties properties) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    public Mono<CachedPrediction> get(String cacheKey) {
        return redisTemplate
                .opsForValue()
                .get(cacheKey)
                .flatMap(
                        json -> {
                            try {
                                return Mono.just(objectMapper.readValue(json, CachedPrediction.class));
                            } catch (Exception e) {
                                log.warn("failed to deserialize cache entry {}", cacheKey, e);
                                return Mono.empty();
                            }
                        });
    }

    /** Fire-and-forget: a failed cache write should never fail or slow down the request. */
    public void putAsync(String cacheKey, CachedPrediction value) {
        try {
            String json = objectMapper.writeValueAsString(value);
            redisTemplate
                    .opsForValue()
                    .set(cacheKey, json, Duration.ofSeconds(properties.ttlSeconds()))
                    .subscribe(v -> {}, error -> log.warn("failed to write cache entry {}", cacheKey, error));
        } catch (Exception e) {
            log.warn("failed to serialize cache entry {}", cacheKey, e);
        }
    }
}

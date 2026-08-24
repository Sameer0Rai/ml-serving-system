package com.gateway.app.admission;

import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "gateway.fair-queue")
public record FairQueueProperties(Map<String, Integer> tierWeights, Map<String, PoolConcurrency> pools) {

    public record PoolConcurrency(int concurrency) {}

    public int weightForTier(String tier) {
        Integer weight = tierWeights().get(tier);
        if (weight != null) {
            return weight;
        }
        return tierWeights().getOrDefault("free", 1);
    }

    public int concurrencyFor(String workerPool) {
        PoolConcurrency config = pools().get(workerPool);
        if (config == null) {
            throw new IllegalStateException(
                    "no gateway.fair-queue.pools config for worker pool '" + workerPool + "'");
        }
        return config.concurrency();
    }
}

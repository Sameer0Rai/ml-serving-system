package com.gateway.app.resilience;

import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "gateway")
public record DeadlineProperties(Map<String, PoolTimeout> deadline) {

    public record PoolTimeout(long timeoutMs) {}

    public long timeoutMsFor(String workerPool) {
        PoolTimeout config = deadline().get(workerPool);
        if (config == null) {
            throw new IllegalStateException("no gateway.deadline config for worker pool '" + workerPool + "'");
        }
        return config.timeoutMs();
    }
}

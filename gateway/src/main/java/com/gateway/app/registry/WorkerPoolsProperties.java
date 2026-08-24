package com.gateway.app.registry;

import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Maps logical worker-pool names (model_versions.worker_pool) to base URLs. */
@ConfigurationProperties(prefix = "gateway")
public record WorkerPoolsProperties(Map<String, String> workerPools) {}

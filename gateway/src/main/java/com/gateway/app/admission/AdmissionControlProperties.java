package com.gateway.app.admission;

import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "gateway")
public record AdmissionControlProperties(Map<String, PoolLimit> admissionControl) {

    /** N (max in-flight-or-queued before shedding) via Little's Law: N ~= target_rps * latency_budget_seconds. */
    public record PoolLimit(double targetRps, double latencyBudgetSeconds) {
        public int maxQueueDepth() {
            return Math.max(1, (int) Math.ceil(targetRps() * latencyBudgetSeconds()));
        }
    }

    public PoolLimit forPool(String workerPool) {
        PoolLimit limit = admissionControl().get(workerPool);
        if (limit == null) {
            throw new IllegalStateException(
                    "no gateway.admission-control config for worker pool '" + workerPool + "'");
        }
        return limit;
    }
}

package com.gateway.app.admission;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Service;

/**
 * Gateway-side load shedding, per worker pool. Tracks how many requests are
 * currently admitted (queued in the fair-queue or in flight against the
 * worker) for a pool and rejects with 429 once that count would exceed N,
 * where N comes from Little's Law (target_rps * latency_budget_seconds)
 * rather than a guessed constant -- the same shape as the Week 3 tenant
 * rate limiter, but keyed by worker pool instead of tenant, and enforced
 * in-process (no Redis round trip) since admission state only needs to be
 * consistent within this gateway instance's own view of a pool's load.
 */
@Service
public class AdmissionControlService {

    private final AdmissionControlProperties properties;
    private final Map<String, AtomicInteger> admitted = new ConcurrentHashMap<>();

    public AdmissionControlService(AdmissionControlProperties properties) {
        this.properties = properties;
    }

    /** Synchronous and throwing on purpose -- callers run this inside a Mono.defer(...). */
    public void enter(String workerPool) {
        AdmissionControlProperties.PoolLimit limit = properties.forPool(workerPool);
        AtomicInteger counter = admitted.computeIfAbsent(workerPool, key -> new AtomicInteger());
        int current = counter.incrementAndGet();
        if (current > limit.maxQueueDepth()) {
            counter.decrementAndGet();
            throw new AdmissionRejectedException(workerPool, limit.latencyBudgetSeconds());
        }
    }

    public void exit(String workerPool) {
        AtomicInteger counter = admitted.get(workerPool);
        if (counter != null) {
            counter.updateAndGet(value -> Math.max(0, value - 1));
        }
    }
}

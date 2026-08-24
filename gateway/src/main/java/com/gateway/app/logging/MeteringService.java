package com.gateway.app.logging;

import com.gateway.app.auth.AuthenticatedTenant;
import com.gateway.app.entity.RequestLog;
import com.gateway.app.repository.RequestLogRepository;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import reactor.core.scheduler.Schedulers;

/**
 * Writes request_logs rows without blocking the response path. Called after
 * the response body is already built; the save is subscribed independently
 * so a slow or failing insert never adds latency or fails the request.
 *
 * Also increments the live Prometheus counters (Week 6) -- per-tenant
 * request counts, cache hit rate, and degraded-response rate are all
 * derivable from request_logs via SQL, but a dashboard wants them as a
 * running rate without querying Postgres on every refresh.
 */
@Service
public class MeteringService {

    private static final Logger log = LoggerFactory.getLogger(MeteringService.class);

    private final RequestLogRepository requestLogRepository;
    private final MeterRegistry meterRegistry;

    public MeteringService(RequestLogRepository requestLogRepository, MeterRegistry meterRegistry) {
        this.requestLogRepository = requestLogRepository;
        this.meterRegistry = meterRegistry;
    }

    public void logAsync(
            AuthenticatedTenant tenant,
            String requestedModel,
            String resolvedAlias,
            int statusCode,
            double latencyMs,
            boolean cacheHit,
            String errorMessage,
            boolean degraded) {
        if (tenant == null) {
            return;
        }
        RequestLog entry =
                RequestLog.forInsert(
                        tenant.tenantId(),
                        tenant.apiKeyId(),
                        requestedModel,
                        resolvedAlias,
                        statusCode,
                        latencyMs,
                        cacheHit,
                        errorMessage,
                        degraded);
        requestLogRepository
                .save(entry)
                .subscribeOn(Schedulers.boundedElastic())
                .subscribe(saved -> {}, error -> log.warn("failed to write request log", error));

        meterRegistry
                .counter(
                        "gateway.requests",
                        "tenant", tenant.tenantName(),
                        "model", requestedModel == null ? "unknown" : requestedModel,
                        "status", String.valueOf(statusCode),
                        "cache_hit", String.valueOf(cacheHit),
                        "degraded", String.valueOf(degraded))
                .increment();
    }
}

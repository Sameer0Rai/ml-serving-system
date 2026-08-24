package com.gateway.app.registry;

import com.gateway.app.proxy.WorkerProxyService;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * Fire-and-forget mirroring of live /v1/predict traffic to a family's
 * shadow-status candidate(s), per docs/PLAN.md ("shadow mode: mirror to a
 * candidate, compare, don't serve"). Scoped to classification only --
 * mirroring a full LLM generation would double compute cost for a
 * comparison signal that's a much more natural fit for classification
 * accuracy anyway, so /v1/generate never calls this.
 *
 * Deliberately bypasses WorkerCallPipeline entirely (no admission control,
 * fair queueing, or circuit breaker) -- routing shadow calls through the
 * same admission budget as production traffic would let evaluation load
 * throttle real requests, defeating the entire "never affects the primary
 * response" point of shadow mode. Known simplification: a shadow worker
 * has no backpressure of its own here and could be overwhelmed under high
 * production volume -- acceptable for a comparison/evaluation feature, not
 * appropriate if shadow traffic ever needed the same reliability guarantees
 * as production serving.
 *
 * The comparison itself is just a structured log line for now, not a
 * dedicated results table -- reading logs is enough to evaluate a
 * candidate model by hand; building an automated diff/scoring pipeline
 * would be real additional scope beyond what routing traffic to a
 * candidate needs to prove out.
 */
@Service
public class ShadowTrafficService {

    private static final Logger log = LoggerFactory.getLogger(ShadowTrafficService.class);

    private final WorkerProxyService workerProxyService;

    public ShadowTrafficService(WorkerProxyService workerProxyService) {
        this.workerProxyService = workerProxyService;
    }

    public void mirror(List<ShadowTarget> shadows, List<String> texts) {
        for (ShadowTarget shadow : shadows) {
            // Mono.defer, not a direct workerProxyService.classify(...) call --
            // WorkerProxyService builds its WebClient request body eagerly
            // (Map.of(...), which throws NPE on any null value), so calling it
            // directly here would throw synchronously on this thread, inside
            // PredictController's doOnNext, corrupting the primary response
            // this method is documented to never affect. Deferring means any
            // such exception surfaces only after subscribeOn hands off to
            // boundedElastic, landing in the error consumer below instead.
            Mono.defer(() -> workerProxyService.classify(shadow.baseUrl(), texts))
                    .subscribeOn(Schedulers.boundedElastic())
                    .subscribe(
                            response ->
                                    log.info(
                                            "shadow classify alias={} model_version={} latency_ms={}",
                                            shadow.alias(),
                                            response.modelVersion(),
                                            response.latencyMs()),
                            error -> log.warn("shadow classify failed alias={}", shadow.alias(), error));
        }
    }
}

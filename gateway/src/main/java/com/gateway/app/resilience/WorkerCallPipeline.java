package com.gateway.app.resilience;

import com.gateway.app.admission.AdmissionControlService;
import com.gateway.app.admission.FairQueueGate;
import com.gateway.app.proxy.WorkerUnavailableException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.reactor.circuitbreaker.operator.CircuitBreakerOperator;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.util.retry.Retry;

/**
 * The Week 5 request pipeline shared by /v1/predict and /v1/generate:
 * admission control -> fair queueing -> deadline check -> retry (transient
 * blips only) -> circuit breaker -> the actual worker call. One place so
 * the composition isn't duplicated between the two endpoints.
 *
 * Ordering choices (see choices.md for the full reasoning):
 * - Retry wraps a SINGLE circuit-breaker-guarded attempt (not the reverse),
 *   so the breaker's failure window sees every attempt individually and
 *   trips promptly on a genuinely-down pool.
 * - The fair-queue slot is held across an entire retry sequence, not
 *   released/reacquired per attempt -- retries here are small and fast
 *   (blip-handling), so holding the slot slightly longer is the right
 *   tradeoff versus reopening the fairness ordering mid-retry.
 * - No Resilience4j Bulkhead: FairQueueGate's own inFlight counter is the
 *   single source of truth for pool concurrency; a second independent
 *   limiter would just be a drift risk.
 */
@Component
public class WorkerCallPipeline {

    private final AdmissionControlService admissionControlService;
    private final FairQueueGate fairQueueGate;
    private final DeadlineProperties deadlineProperties;
    private final CircuitBreakerRegistry circuitBreakerRegistry;

    public WorkerCallPipeline(
            AdmissionControlService admissionControlService,
            FairQueueGate fairQueueGate,
            DeadlineProperties deadlineProperties,
            CircuitBreakerRegistry circuitBreakerRegistry) {
        this.admissionControlService = admissionControlService;
        this.fairQueueGate = fairQueueGate;
        this.deadlineProperties = deadlineProperties;
        this.circuitBreakerRegistry = circuitBreakerRegistry;
    }

    /** One-shot: admits, waits for a fair-queue turn, calls, and releases -- for non-streaming callers. */
    public <T> Mono<T> guard(String workerPool, Long tenantId, String tier, Supplier<Mono<T>> call) {
        return admitAndAcquire(workerPool, tenantId, tier)
                .flatMap(
                        ticket ->
                                protect(ticket, call)
                                        .doFinally(signal -> ticket.release()));
    }

    /**
     * Two-phase form for streaming callers that need the ticket to build a
     * response (e.g. an SSE ResponseEntity) before the worker call starts,
     * and must release the ticket themselves once their own stream ends.
     */
    public Mono<Ticket> admitAndAcquire(String workerPool, Long tenantId, String tier) {
        return Mono.defer(
                () -> {
                    // Throws synchronously (AdmissionRejectedException) if the pool
                    // is already over capacity -- Mono.defer turns that into an
                    // error signal with nothing left to clean up.
                    admissionControlService.enter(workerPool);
                    long deadlineEpochMs = System.currentTimeMillis() + deadlineProperties.timeoutMsFor(workerPool);
                    AtomicBoolean granted = new AtomicBoolean(false);

                    return fairQueueGate
                            .acquire(workerPool, tenantId, tier)
                            .doOnSuccess(v -> granted.set(true))
                            // Hop off whatever thread called release() (another
                            // request's completion) before this ticket's own work
                            // starts, so a cascade of releases doesn't run worker
                            // calls synchronously on a foreign thread.
                            .publishOn(Schedulers.parallel())
                            .thenReturn(new Ticket(this, workerPool, tenantId, deadlineEpochMs))
                            .doFinally(
                                    signal -> {
                                        // Only reached without ever handing back a
                                        // Ticket if fair-queue acquisition itself was
                                        // cancelled/failed while still queued -- no one
                                        // else will call ticket.release(), so admission
                                        // control must be exited here instead.
                                        if (!granted.get()) {
                                            admissionControlService.exit(workerPool);
                                        }
                                    });
                });
    }

    public <T> Mono<T> protect(Ticket ticket, Supplier<Mono<T>> call) {
        CircuitBreaker breaker = circuitBreakerRegistry.circuitBreaker(ticket.workerPool);
        return Mono.defer(
                        () -> {
                            if (System.currentTimeMillis() >= ticket.deadlineEpochMs) {
                                return Mono.error(
                                        new DeadlineExceededException(
                                                "deadline exceeded before calling worker pool '"
                                                        + ticket.workerPool
                                                        + "'"));
                            }
                            return call.get().transformDeferred(CircuitBreakerOperator.of(breaker));
                        })
                .retryWhen(retrySpec(ticket.deadlineEpochMs));
    }

    /** Streaming variant: never retries once at least one element has already been emitted downstream. */
    public <T> Flux<T> protectStream(Ticket ticket, Supplier<Flux<T>> call) {
        CircuitBreaker breaker = circuitBreakerRegistry.circuitBreaker(ticket.workerPool);
        AtomicBoolean startedStreaming = new AtomicBoolean(false);
        return Flux.defer(
                        () -> {
                            if (System.currentTimeMillis() >= ticket.deadlineEpochMs) {
                                return Flux.<T>error(
                                        new DeadlineExceededException(
                                                "deadline exceeded before calling worker pool '"
                                                        + ticket.workerPool
                                                        + "'"));
                            }
                            return call.get()
                                    .doOnNext(v -> startedStreaming.set(true))
                                    .transformDeferred(CircuitBreakerOperator.of(breaker));
                        })
                .retryWhen(
                        Retry.backoff(2, Duration.ofMillis(50))
                                .maxBackoff(Duration.ofMillis(250))
                                .jitter(0.5)
                                .filter(
                                        ex ->
                                                !startedStreaming.get()
                                                        && isRetryable(ex)
                                                        && System.currentTimeMillis() < ticket.deadlineEpochMs));
    }

    private Retry retrySpec(long deadlineEpochMs) {
        return Retry.backoff(2, Duration.ofMillis(50))
                .maxBackoff(Duration.ofMillis(250))
                .jitter(0.5)
                .filter(ex -> isRetryable(ex) && System.currentTimeMillis() < deadlineEpochMs);
    }

    private boolean isRetryable(Throwable ex) {
        if (ex instanceof CallNotPermittedException || ex instanceof DeadlineExceededException) {
            // Breaker is open (retrying just burns time against a pool we
            // already know is down) or the budget is already spent -- let
            // both propagate immediately rather than retry.
            return false;
        }
        return ex instanceof WorkerUnavailableException;
    }

    public static final class Ticket {
        private final WorkerCallPipeline pipeline;
        private final String workerPool;
        private final Long tenantId;
        private final long deadlineEpochMs;
        private final AtomicBoolean released = new AtomicBoolean(false);

        private Ticket(WorkerCallPipeline pipeline, String workerPool, Long tenantId, long deadlineEpochMs) {
            this.pipeline = pipeline;
            this.workerPool = workerPool;
            this.tenantId = tenantId;
            this.deadlineEpochMs = deadlineEpochMs;
        }

        public long deadlineEpochMs() {
            return deadlineEpochMs;
        }

        public void release() {
            if (released.compareAndSet(false, true)) {
                pipeline.fairQueueGate.release(workerPool, tenantId);
                pipeline.admissionControlService.exit(workerPool);
            }
        }
    }
}

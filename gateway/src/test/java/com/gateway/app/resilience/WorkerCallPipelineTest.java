package com.gateway.app.resilience;

import static org.assertj.core.api.Assertions.assertThat;

import com.gateway.app.admission.AdmissionControlProperties;
import com.gateway.app.admission.AdmissionControlService;
import com.gateway.app.admission.FairQueueGate;
import com.gateway.app.admission.FairQueueProperties;
import com.gateway.app.proxy.WorkerUnavailableException;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/**
 * Covers the pipeline's two most consequential behaviors (see its Javadoc
 * and choices.md for the full ordering rationale): retrying only genuinely
 * transient WorkerUnavailableException failures, and refusing to even start
 * a worker call once the deadline has already passed.
 */
class WorkerCallPipelineTest {

    private static final String POOL = "test-pool";

    @Test
    void retriesATransientFailureAndSucceedsWithinTheRetryBudget() {
        WorkerCallPipeline pipeline = pipeline(10_000);
        AtomicInteger attempts = new AtomicInteger();

        Mono<String> result =
                pipeline.guard(
                        POOL,
                        1L,
                        "free",
                        () -> {
                            int attempt = attempts.incrementAndGet();
                            if (attempt < 3) {
                                return Mono.error(new WorkerUnavailableException("worker unreachable"));
                            }
                            return Mono.just("ok");
                        });

        StepVerifier.create(result).expectNext("ok").verifyComplete();
        assertThat(attempts).hasValue(3); // 2 retries + the attempt that finally succeeds
    }

    @Test
    void doesNotRetryANonTransientFailure() {
        WorkerCallPipeline pipeline = pipeline(10_000);
        AtomicInteger attempts = new AtomicInteger();

        Mono<String> result =
                pipeline.guard(
                        POOL,
                        1L,
                        "free",
                        () -> {
                            attempts.incrementAndGet();
                            // Not a WorkerUnavailableException -- isRetryable()
                            // must treat this as non-transient and propagate
                            // immediately rather than burning the retry budget.
                            return Mono.error(new IllegalStateException("business logic failure"));
                        });

        StepVerifier.create(result).expectError(IllegalStateException.class).verify();
        assertThat(attempts).hasValue(1);
    }

    @Test
    void alreadyExpiredDeadlineShortCircuitsWithoutCallingTheWorker() throws InterruptedException {
        // Negative timeout -- the deadline is already in the past the moment
        // the ticket is created.
        WorkerCallPipeline pipeline = pipeline(-1);
        AtomicInteger callCount = new AtomicInteger();

        Mono<String> result =
                pipeline.guard(
                        POOL,
                        1L,
                        "free",
                        () -> {
                            callCount.incrementAndGet();
                            return Mono.just("should never run");
                        });

        StepVerifier.create(result).expectError(DeadlineExceededException.class).verify();
        assertThat(callCount).hasValue(0);
    }

    private static WorkerCallPipeline pipeline(long deadlineTimeoutMs) {
        AdmissionControlProperties admissionControlProperties =
                new AdmissionControlProperties(Map.of(POOL, new AdmissionControlProperties.PoolLimit(1000, 1000)));
        FairQueueProperties fairQueueProperties =
                new FairQueueProperties(
                        Map.of("free", 1, "pro", 5), Map.of(POOL, new FairQueueProperties.PoolConcurrency(10)));
        DeadlineProperties deadlineProperties =
                new DeadlineProperties(Map.of(POOL, new DeadlineProperties.PoolTimeout(deadlineTimeoutMs)));

        return new WorkerCallPipeline(
                new AdmissionControlService(admissionControlProperties),
                new FairQueueGate(fairQueueProperties),
                deadlineProperties,
                CircuitBreakerRegistry.ofDefaults());
    }
}

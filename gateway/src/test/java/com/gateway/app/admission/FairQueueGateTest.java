package com.gateway.app.admission;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class FairQueueGateTest {

    private static final String POOL = "pool-a";

    @Test
    void secondAcquireBlocksUntilTheFirstReleasesTheOnlyConcurrencySlot() {
        FairQueueGate gate = gateWithConcurrency(1);

        StepVerifier.create(gate.acquire(POOL, 1L, "free")).verifyComplete();

        Mono<Void> second = gate.acquire(POOL, 2L, "free");
        StepVerifier.create(second).then(() -> gate.release(POOL, 1L)).verifyComplete();
    }

    @Test
    void cancelledWaiterIsRemovedAndDoesNotBlockLaterDispatch() {
        FairQueueGate gate = gateWithConcurrency(1);
        // Hold the only slot.
        StepVerifier.create(gate.acquire(POOL, 1L, "free")).verifyComplete();

        // Queue a second acquire, then cancel it before it's ever granted.
        StepVerifier.create(gate.acquire(POOL, 2L, "free")).thenCancel().verify(Duration.ofSeconds(1));

        // A third tenant's acquire, queued after the cancelled one, must
        // still be reachable once the slot frees up -- the cancelled waiter
        // must not leave a dangling, ungrantable entry in front of it.
        Mono<Void> third = gate.acquire(POOL, 3L, "free");
        StepVerifier.create(third).then(() -> gate.release(POOL, 1L)).verifyComplete();
    }

    /**
     * Deficit Round Robin's whole point (see FairQueueGate's Javadoc): a
     * low-weight tenant with a steady backlog gets interleaved turns rather
     * than waiting behind a high-weight tenant's entire queued burst. Weight
     * 5 vs weight 1, high-weight tenant enqueues 5 waiters up front -- the
     * low-weight tenant's single waiter must still be granted second, not
     * sixth.
     */
    @Test
    void lowWeightTenantIsInterleavedRatherThanStarvedBehindAHighWeightBacklog() {
        FairQueueProperties properties =
                new FairQueueProperties(
                        Map.of("low", 1, "high", 5), Map.of(POOL, new FairQueueProperties.PoolConcurrency(1)));
        FairQueueGate gate = new FairQueueGate(properties);
        List<Long> grantOrder = new CopyOnWriteArrayList<>();

        long placeholderTenant = 0L;
        long highWeightTenant = 2L;
        long lowWeightTenant = 1L;

        // Placeholder occupies the single concurrency slot so the waiters
        // below all genuinely queue instead of being granted on arrival.
        StepVerifier.create(gate.acquire(POOL, placeholderTenant, "low")).verifyComplete();

        for (int i = 0; i < 5; i++) {
            gate.acquire(POOL, highWeightTenant, "high").doOnSuccess(v -> grantOrder.add(highWeightTenant)).subscribe();
        }
        gate.acquire(POOL, lowWeightTenant, "low").doOnSuccess(v -> grantOrder.add(lowWeightTenant)).subscribe();

        // Free the slot six times, once per queued waiter (5 high + 1 low).
        for (int i = 0; i < 6; i++) {
            gate.release(POOL, placeholderTenant);
        }

        assertThat(grantOrder)
                .as("high-weight tenant's first waiter, then the low-weight tenant, "
                        + "not all 5 high-weight waiters before the low-weight one")
                .containsExactly(
                        highWeightTenant,
                        lowWeightTenant,
                        highWeightTenant,
                        highWeightTenant,
                        highWeightTenant,
                        highWeightTenant);
    }

    private static FairQueueGate gateWithConcurrency(int concurrency) {
        FairQueueProperties properties =
                new FairQueueProperties(
                        Map.of("free", 1, "pro", 5),
                        Map.of(POOL, new FairQueueProperties.PoolConcurrency(concurrency)));
        return new FairQueueGate(properties);
    }
}

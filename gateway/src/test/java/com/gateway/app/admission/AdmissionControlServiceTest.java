package com.gateway.app.admission;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * N (max queue depth) here is Little's Law: target_rps * latency_budget_seconds,
 * rounded up. See AdmissionControlProperties.PoolLimit#maxQueueDepth.
 */
class AdmissionControlServiceTest {

    private AdmissionControlService serviceWithMaxQueueDepth(int maxQueueDepth) {
        // target-rps * latency-budget-seconds = maxQueueDepth exactly.
        AdmissionControlProperties properties =
                new AdmissionControlProperties(
                        Map.of("fast-path", new AdmissionControlProperties.PoolLimit(maxQueueDepth, 1)));
        return new AdmissionControlService(properties);
    }

    @Test
    void admitsUpToTheLittlesLawDerivedLimit() {
        AdmissionControlService service = serviceWithMaxQueueDepth(2);

        service.enter("fast-path");
        service.enter("fast-path");

        assertThatThrownBy(() -> service.enter("fast-path"))
                .isInstanceOf(AdmissionRejectedException.class);
    }

    @Test
    void rejectionDoesNotPermanentlyConsumeASlot() {
        AdmissionControlService service = serviceWithMaxQueueDepth(1);

        service.enter("fast-path");
        assertThatThrownBy(() -> service.enter("fast-path"))
                .isInstanceOf(AdmissionRejectedException.class);

        // The rejected attempt must have decremented back to 1, not left the
        // counter at 2 -- otherwise the pool would wrongly stay saturated
        // forever even after the one real occupant exits.
        service.exit("fast-path");
        assertThatCode(() -> service.enter("fast-path")).doesNotThrowAnyException();
    }

    @Test
    void exitNeverGoesBelowZero() {
        AdmissionControlService service = serviceWithMaxQueueDepth(1);

        service.exit("fast-path"); // no matching enter() -- must not underflow
        service.exit("fast-path");

        // Counter should still behave as if it were 0: two enters should be
        // rejectable only per the configured limit of 1, not off-by-one from
        // an underflowed negative counter.
        service.enter("fast-path");
        assertThatThrownBy(() -> service.enter("fast-path"))
                .isInstanceOf(AdmissionRejectedException.class);
    }

    @Test
    void rejectionCarriesTheConfiguredLatencyBudgetAsRetryAfter() {
        AdmissionControlProperties properties =
                new AdmissionControlProperties(
                        Map.of("slow-path", new AdmissionControlProperties.PoolLimit(1, 1)));
        AdmissionControlService service = new AdmissionControlService(properties);
        service.enter("slow-path"); // fills the maxQueueDepth=1 limit

        AdmissionRejectedException ex =
                (AdmissionRejectedException) catchThrowable(() -> service.enter("slow-path"));

        assertThat(ex.retryAfterSeconds()).isEqualTo(1);
    }

    @Test
    void unconfiguredPoolThrowsIllegalStateException() {
        AdmissionControlService service = serviceWithMaxQueueDepth(1);

        assertThatThrownBy(() -> service.enter("unconfigured-pool"))
                .isInstanceOf(IllegalStateException.class);
    }
}

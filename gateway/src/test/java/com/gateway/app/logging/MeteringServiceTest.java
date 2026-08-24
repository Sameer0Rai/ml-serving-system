package com.gateway.app.logging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.gateway.app.auth.AuthenticatedTenant;
import com.gateway.app.entity.RequestLog;
import com.gateway.app.repository.RequestLogRepository;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Mono;

/**
 * Real/embedded Postgres was flagged as needed for this class in an earlier
 * session note -- reconsidered: logAsync() is plain glue code (build a
 * RequestLog, call save(), increment a counter), fully verifiable against a
 * mocked repository the same way ModelResolverTest verifies ModelResolver.
 * A real database would only be needed to verify the SQL/column mapping
 * itself, which R2DBC's generated repository already handles.
 */
class MeteringServiceTest {

    private RequestLogRepository requestLogRepository;
    private MeterRegistry meterRegistry;
    private MeteringService service;

    @BeforeEach
    void setUp() {
        requestLogRepository = mock(RequestLogRepository.class);
        meterRegistry = new SimpleMeterRegistry(); // real, in-memory -- no need to mock Micrometer
        service = new MeteringService(requestLogRepository, meterRegistry);
    }

    @Test
    void savesARequestLogRowWithTheGivenFields() {
        when(requestLogRepository.save(any()))
                .thenReturn(Mono.just(RequestLog.forInsert(7L, 3L, "m", "m-v1", 200, 42.5, true, null, false)));
        AuthenticatedTenant tenant = new AuthenticatedTenant(7L, 3L, "acme", "pro");

        service.logAsync(tenant, "clinc150-intent", "clinc150-intent-v1", 200, 42.5, true, null, false);

        // save() runs via subscribeOn(Schedulers.boundedElastic()) -- the
        // subscription itself is dispatched asynchronously, so a bare
        // verify() immediately after logAsync() returns could race it.
        ArgumentCaptor<RequestLog> captor = ArgumentCaptor.forClass(RequestLog.class);
        verify(requestLogRepository, timeout(1000)).save(captor.capture());
        RequestLog logged = captor.getValue();
        assertThat(logged.tenantId()).isEqualTo(7L);
        assertThat(logged.apiKeyId()).isEqualTo(3L);
        assertThat(logged.requestedModel()).isEqualTo("clinc150-intent");
        assertThat(logged.resolvedAlias()).isEqualTo("clinc150-intent-v1");
        assertThat(logged.statusCode()).isEqualTo(200);
        assertThat(logged.latencyMs()).isEqualTo(42.5);
        assertThat(logged.cacheHit()).isTrue();
        assertThat(logged.degraded()).isFalse();
    }

    @Test
    void doesNotWriteARowWhenTenantIsNull() {
        // No authenticated tenant to attribute the row to (e.g. a rejected
        // 401) -- matches the auth filter's own behavior, verified at the
        // filter layer in ApiKeyAuthFilterTest.
        service.logAsync(null, "clinc150-intent", null, 401, 1.0, false, "invalid API key", false);

        verifyNoInteractions(requestLogRepository);
    }

    @Test
    void incrementsTheRequestCounterWithTheExpectedTags() {
        when(requestLogRepository.save(any())).thenReturn(Mono.never());
        AuthenticatedTenant tenant = new AuthenticatedTenant(7L, 3L, "acme", "pro");

        service.logAsync(tenant, "clinc150-intent", "clinc150-intent-v1", 200, 42.5, true, null, false);

        double count =
                meterRegistry
                        .counter(
                                "gateway.requests",
                                "tenant", "acme",
                                "model", "clinc150-intent",
                                "status", "200",
                                "cache_hit", "true",
                                "degraded", "false")
                        .count();
        assertThat(count).isEqualTo(1.0);
    }

    @Test
    void unknownModelTagIsUsedWhenRequestedModelIsNull() {
        when(requestLogRepository.save(any())).thenReturn(Mono.never());
        AuthenticatedTenant tenant = new AuthenticatedTenant(7L, 3L, "acme", "free");

        service.logAsync(tenant, null, null, 404, 5.0, false, "model not found", false);

        double count =
                meterRegistry
                        .counter(
                                "gateway.requests",
                                "tenant", "acme",
                                "model", "unknown",
                                "status", "404",
                                "cache_hit", "false",
                                "degraded", "false")
                        .count();
        assertThat(count).isEqualTo(1.0);
    }

    @Test
    void aFailedSaveNeverThrowsBackToTheCaller() {
        when(requestLogRepository.save(any())).thenReturn(Mono.error(new RuntimeException("db down")));
        AuthenticatedTenant tenant = new AuthenticatedTenant(7L, 3L, "acme", "pro");

        // logAsync() must swallow the failure (logged server-side only) --
        // never propagate it back to the request path that called it.
        assertThatCode(() -> service.logAsync(tenant, "m", "m-v1", 500, 1.0, false, "err", false))
                .doesNotThrowAnyException();
    }
}

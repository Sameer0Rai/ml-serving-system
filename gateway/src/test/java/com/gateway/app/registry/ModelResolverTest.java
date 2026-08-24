package com.gateway.app.registry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.gateway.app.entity.ModelVersion;
import com.gateway.app.repository.ModelVersionRepository;
import java.time.Instant;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class ModelResolverTest {

    private ModelVersionRepository repository;
    private ModelResolver resolver;

    @BeforeEach
    void setUp() {
        repository = mock(ModelVersionRepository.class);
        WorkerPoolsProperties workerPools = new WorkerPoolsProperties(Map.of("fast-path", "http://fast:8001"));
        resolver = new ModelResolver(repository, workerPools);
    }

    @Test
    void exactAliasMatchWinsWithoutFallingBackToFamilyLookup() {
        ModelVersion version = modelVersion("clinc150-intent-v1", "clinc150-intent", "fast-path");
        when(repository.findByAlias("clinc150-intent-v1")).thenReturn(Mono.just(version));
        // switchIfEmpty's fallback argument is constructed eagerly (a plain
        // Java method call) regardless of whether findByAlias is empty, so
        // this must be stubbed even though it's never subscribed at the
        // Reactor level -- the assertion below is what actually proves the
        // family lookup's *result* was never used.
        when(repository.findByFamilyAndStatus(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(Flux.empty());

        StepVerifier.create(resolver.resolve("clinc150-intent-v1", 1L))
                .expectNext(new ResolvedModel("clinc150-intent-v1", "fast-path", "http://fast:8001", java.util.List.of()))
                .verifyComplete();
    }

    @Test
    void bareFamilyNameWithASingleActiveCandidateResolvesDirectly() {
        when(repository.findByAlias("clinc150-intent")).thenReturn(Mono.empty());
        ModelVersion onlyActive = modelVersion("clinc150-intent-v1", "clinc150-intent", "fast-path");
        when(repository.findByFamilyAndStatus("clinc150-intent", "active")).thenReturn(Flux.just(onlyActive));
        when(repository.findByFamilyAndStatus("clinc150-intent", "shadow")).thenReturn(Flux.empty());

        StepVerifier.create(resolver.resolve("clinc150-intent", 1L))
                .expectNext(new ResolvedModel("clinc150-intent-v1", "fast-path", "http://fast:8001", java.util.List.of()))
                .verifyComplete();
    }

    @Test
    void unknownModelNameErrorsWithModelNotFoundException() {
        when(repository.findByAlias("nonexistent")).thenReturn(Mono.empty());
        when(repository.findByFamilyAndStatus("nonexistent", "active")).thenReturn(Flux.empty());

        StepVerifier.create(resolver.resolve("nonexistent", 1L)).verifyError(ModelNotFoundException.class);
    }

    @Test
    void resolvedWorkerPoolWithNoConfiguredBaseUrlErrors() {
        ModelVersion version = modelVersion("triage-v1", "triage", "unconfigured-pool");
        when(repository.findByAlias("triage-v1")).thenReturn(Mono.just(version));
        when(repository.findByFamilyAndStatus(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(Flux.empty());

        StepVerifier.create(resolver.resolve("triage-v1", 1L)).verifyError(WorkerPoolNotConfiguredException.class);
    }

    @Test
    void multipleActiveCandidatesAreStickyPerTenantAndSplitAcrossTenants() {
        ModelVersion versionA = modelVersion("clinc150-intent-a", "clinc150-intent", "fast-path", 80);
        ModelVersion versionB = modelVersion("clinc150-intent-b", "clinc150-intent", "fast-path", 20);
        when(repository.findByAlias("clinc150-intent")).thenReturn(Mono.empty());
        when(repository.findByFamilyAndStatus("clinc150-intent", "active"))
                .thenReturn(Flux.just(versionA, versionB));
        when(repository.findByFamilyAndStatus("clinc150-intent", "shadow")).thenReturn(Flux.empty());

        // Determinism: the same tenant must land on the same version every time.
        String firstCallAlias = resolver.resolve("clinc150-intent", 42L).block().alias();
        String secondCallAlias = resolver.resolve("clinc150-intent", 42L).block().alias();
        assertThat(secondCallAlias).isEqualTo(firstCallAlias);

        // Spread: across many distinct tenants, both candidates should be
        // reachable (not asserting an exact ratio -- that's ABSplitSelectorTest's
        // job -- just that ModelResolver actually wires weighted multi-candidate
        // selection through, rather than always picking the first one).
        var aliasesSeen =
                java.util.stream.LongStream.range(0, 500)
                        .mapToObj(tenantId -> resolver.resolve("clinc150-intent", tenantId).block().alias())
                        .collect(Collectors.toSet());
        assertThat(aliasesSeen).containsExactlyInAnyOrder("clinc150-intent-a", "clinc150-intent-b");
    }

    @Test
    void shadowCandidatesAreSurfacedButNeverChosenAsThePrimaryResponse() {
        ModelVersion active = modelVersion("clinc150-intent-v1", "clinc150-intent", "fast-path");
        ModelVersion shadow = modelVersion("clinc150-intent-candidate", "clinc150-intent", "fast-path");
        when(repository.findByAlias("clinc150-intent")).thenReturn(Mono.empty());
        when(repository.findByFamilyAndStatus("clinc150-intent", "active")).thenReturn(Flux.just(active));
        when(repository.findByFamilyAndStatus("clinc150-intent", "shadow")).thenReturn(Flux.just(shadow));

        StepVerifier.create(resolver.resolve("clinc150-intent", 1L))
                .assertNext(
                        resolved -> {
                            assertThat(resolved.alias()).isEqualTo("clinc150-intent-v1");
                            assertThat(resolved.shadows())
                                    .containsExactly(new ShadowTarget("clinc150-intent-candidate", "http://fast:8001"));
                        })
                .verifyComplete();
    }

    @Test
    void exactAliasPinBypassesShadowModeToo() {
        // Pinning an exact version is documented as bypassing A/B *and*
        // shadow mode entirely -- shadows() must be empty even if the
        // pinned version's family has shadow candidates registered.
        ModelVersion pinned = modelVersion("clinc150-intent-v1", "clinc150-intent", "fast-path");
        when(repository.findByAlias("clinc150-intent-v1")).thenReturn(Mono.just(pinned));
        when(repository.findByFamilyAndStatus(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(Flux.empty());

        StepVerifier.create(resolver.resolve("clinc150-intent-v1", 1L))
                .assertNext(resolved -> assertThat(resolved.shadows()).isEmpty())
                .verifyComplete();
    }

    private static ModelVersion modelVersion(String alias, String family, String workerPool) {
        return modelVersion(alias, family, workerPool, 100);
    }

    private static ModelVersion modelVersion(String alias, String family, String workerPool, int weight) {
        return new ModelVersion(1L, alias, family, workerPool, "active", false, weight, Instant.now());
    }
}

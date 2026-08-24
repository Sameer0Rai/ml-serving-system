package com.gateway.app.adminapi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gateway.app.adminapi.dto.CreateModelVersionRequest;
import com.gateway.app.adminapi.dto.CreateTenantRequest;
import com.gateway.app.adminapi.dto.UpdateModelVersionRequest;
import com.gateway.app.auth.ApiKeyHasher;
import com.gateway.app.entity.ApiKey;
import com.gateway.app.entity.ModelVersion;
import com.gateway.app.entity.Tenant;
import com.gateway.app.repository.ApiKeyRepository;
import com.gateway.app.repository.ModelVersionRepository;
import com.gateway.app.repository.TenantRepository;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/**
 * Unit coverage for the CRUD business rules in AdminController -- all
 * repository calls mocked, no real Postgres needed, the same "mock the
 * boundary, test the logic" approach as ModelResolverTest. UsageQueryService
 * (raw DatabaseClient.sql(...)) is deliberately not covered here -- mocking
 * DatabaseClient's fluent chain is brittle enough that a real/embedded
 * Postgres would be the more honest way to test it, which is out of scope
 * for this suite.
 */
class AdminControllerTest {

    private TenantRepository tenantRepository;
    private ApiKeyRepository apiKeyRepository;
    private ModelVersionRepository modelVersionRepository;
    private AdminController controller;

    @BeforeEach
    void setUp() {
        tenantRepository = mock(TenantRepository.class);
        apiKeyRepository = mock(ApiKeyRepository.class);
        modelVersionRepository = mock(ModelVersionRepository.class);
        UsageQueryService usageQueryService = mock(UsageQueryService.class);
        controller =
                new AdminController(tenantRepository, apiKeyRepository, modelVersionRepository, usageQueryService);
    }

    // --- Tenants ---------------------------------------------------------

    @Test
    void createTenantDefaultsTierToFreeWhenNotGiven() {
        when(tenantRepository.save(any())).thenAnswer(inv -> Mono.just(withId((Tenant) inv.getArgument(0), 1L)));

        StepVerifier.create(controller.createTenant(new CreateTenantRequest("acme", null)))
                .assertNext(dto -> assertThat(dto.tier()).isEqualTo("free"))
                .verifyComplete();
    }

    @Test
    void createTenantPassesThroughAnExplicitTier() {
        when(tenantRepository.save(any())).thenAnswer(inv -> Mono.just(withId((Tenant) inv.getArgument(0), 1L)));

        StepVerifier.create(controller.createTenant(new CreateTenantRequest("acme", "pro")))
                .assertNext(dto -> assertThat(dto.tier()).isEqualTo("pro"))
                .verifyComplete();
    }

    // --- API keys ----------------------------------------------------------

    @Test
    void createKeyGeneratesAKeyWhosePrefixAndHashAreInternallyConsistent() {
        ArgumentCaptor<ApiKey> captor = ArgumentCaptor.forClass(ApiKey.class);
        when(apiKeyRepository.save(captor.capture()))
                .thenAnswer(inv -> Mono.just(withId((ApiKey) inv.getArgument(0), 5L)));

        var response = controller.createKey(42L).block();

        ApiKey saved = captor.getValue();
        assertThat(response.key()).startsWith("gw_");
        assertThat(saved.tenantId()).isEqualTo(42L);
        assertThat(saved.keyPrefix()).isEqualTo(response.key().substring(0, 12));
        assertThat(saved.keyHash()).isEqualTo(ApiKeyHasher.sha256Hex(response.key()));
        assertThat(saved.revokedAt()).isNull();
    }

    @Test
    void revokeKeySetsRevokedAtAndReturns200() {
        ApiKey existing = new ApiKey(7L, 1L, "gw_abc123456", "somehash", null, Instant.now());
        when(apiKeyRepository.findById(7L)).thenReturn(Mono.just(existing));
        when(apiKeyRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));

        StepVerifier.create(controller.revokeKey(7L))
                .assertNext(
                        response -> {
                            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
                            assertThat(response.getBody().revokedAt()).isNotNull();
                        })
                .verifyComplete();
    }

    @Test
    void revokeKeyReturns404WhenNotFound() {
        when(apiKeyRepository.findById(999L)).thenReturn(Mono.empty());

        StepVerifier.create(controller.revokeKey(999L))
                .assertNext(response -> assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND))
                .verifyComplete();
    }

    // --- Model versions ------------------------------------------------

    @Test
    void createModelVersionClearsTheExistingFamilyDefaultBeforeSavingWhenIsDefaultTrue() {
        when(modelVersionRepository.clearDefaultForFamily("banking77-intent")).thenReturn(Mono.just(1));
        when(modelVersionRepository.save(any()))
                .thenAnswer(inv -> Mono.just(withId((ModelVersion) inv.getArgument(0), 9L)));

        controller
                .createModelVersion(
                        new CreateModelVersionRequest("banking77-intent-v2", "banking77-intent", "fast-path", true, null))
                .block();

        InOrder order = Mockito.inOrder(modelVersionRepository);
        order.verify(modelVersionRepository).clearDefaultForFamily("banking77-intent");
        order.verify(modelVersionRepository).save(any());
    }

    @Test
    void createModelVersionDoesNotClearTheDefaultWhenIsDefaultIsFalseOrAbsent() {
        when(modelVersionRepository.save(any()))
                .thenAnswer(inv -> Mono.just(withId((ModelVersion) inv.getArgument(0), 9L)));

        controller
                .createModelVersion(
                        new CreateModelVersionRequest("banking77-intent-v2", "banking77-intent", "fast-path", null, null))
                .block();

        verify(modelVersionRepository, never()).clearDefaultForFamily(anyString());
    }

    @Test
    void createModelVersionWeightDefaultsTo100() {
        ArgumentCaptor<ModelVersion> captor = ArgumentCaptor.forClass(ModelVersion.class);
        when(modelVersionRepository.save(captor.capture()))
                .thenAnswer(inv -> Mono.just(withId((ModelVersion) inv.getArgument(0), 9L)));

        controller
                .createModelVersion(new CreateModelVersionRequest("alias", "family", "fast-path", null, null))
                .block();

        assertThat(captor.getValue().weight()).isEqualTo(100);
    }

    @Test
    void updateModelVersionReturns404WhenNotFound() {
        when(modelVersionRepository.findById(999L)).thenReturn(Mono.empty());

        StepVerifier.create(controller.updateModelVersion(999L, new UpdateModelVersionRequest("retired", null)))
                .assertNext(response -> assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND))
                .verifyComplete();
    }

    @Test
    void updateModelVersionPreservesFieldsNotIncludedInThePatch() {
        ModelVersion existing =
                new ModelVersion(3L, "alias", "family", "fast-path", "active", false, 50, Instant.now());
        when(modelVersionRepository.findById(3L)).thenReturn(Mono.just(existing));
        when(modelVersionRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));

        // Only status given -- isDefault/weight/alias/family/workerPool must survive untouched.
        StepVerifier.create(controller.updateModelVersion(3L, new UpdateModelVersionRequest("retired", null)))
                .assertNext(
                        response -> {
                            var dto = response.getBody();
                            assertThat(dto.status()).isEqualTo("retired");
                            assertThat(dto.isDefault()).isFalse();
                            assertThat(dto.weight()).isEqualTo(50);
                            assertThat(dto.alias()).isEqualTo("alias");
                        })
                .verifyComplete();
    }

    @Test
    void updateModelVersionClearsTheFamilyDefaultOnlyWhenTransitioningFromFalseToTrue() {
        ModelVersion existing =
                new ModelVersion(3L, "alias", "family", "fast-path", "active", false, 50, Instant.now());
        when(modelVersionRepository.findById(3L)).thenReturn(Mono.just(existing));
        when(modelVersionRepository.clearDefaultForFamily("family")).thenReturn(Mono.just(1));
        when(modelVersionRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));

        controller.updateModelVersion(3L, new UpdateModelVersionRequest(null, true)).block();

        verify(modelVersionRepository).clearDefaultForFamily("family");
    }

    @Test
    void updateModelVersionDoesNotClearTheDefaultWhenAlreadyDefault() {
        // Already the family default -- re-affirming isDefault=true must not
        // trigger a redundant clear-then-reset of the same row.
        ModelVersion existing =
                new ModelVersion(3L, "alias", "family", "fast-path", "active", true, 50, Instant.now());
        when(modelVersionRepository.findById(3L)).thenReturn(Mono.just(existing));
        when(modelVersionRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));

        controller.updateModelVersion(3L, new UpdateModelVersionRequest(null, true)).block();

        verify(modelVersionRepository, never()).clearDefaultForFamily(eq("family"));
    }

    private static Tenant withId(Tenant tenant, long id) {
        return new Tenant(id, tenant.name(), tenant.tier(), tenant.createdAt());
    }

    private static ApiKey withId(ApiKey apiKey, long id) {
        return new ApiKey(
                id, apiKey.tenantId(), apiKey.keyPrefix(), apiKey.keyHash(), apiKey.revokedAt(), apiKey.createdAt());
    }

    private static ModelVersion withId(ModelVersion modelVersion, long id) {
        return new ModelVersion(
                id,
                modelVersion.alias(),
                modelVersion.family(),
                modelVersion.workerPool(),
                modelVersion.status(),
                modelVersion.isDefault(),
                modelVersion.weight(),
                modelVersion.createdAt());
    }
}

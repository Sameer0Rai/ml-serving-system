package com.gateway.app.adminapi;

import com.gateway.app.adminapi.dto.ApiKeyDto;
import com.gateway.app.adminapi.dto.CreateApiKeyResponse;
import com.gateway.app.adminapi.dto.CreateModelVersionRequest;
import com.gateway.app.adminapi.dto.CreateTenantRequest;
import com.gateway.app.adminapi.dto.ModelVersionDto;
import com.gateway.app.adminapi.dto.TenantDto;
import com.gateway.app.adminapi.dto.UpdateModelVersionRequest;
import com.gateway.app.adminapi.dto.UsageSummaryDto;
import com.gateway.app.auth.ApiKeyHasher;
import com.gateway.app.entity.ApiKey;
import com.gateway.app.entity.ModelVersion;
import com.gateway.app.entity.Tenant;
import com.gateway.app.repository.ApiKeyRepository;
import com.gateway.app.repository.ModelVersionRepository;
import com.gateway.app.repository.TenantRepository;
import java.time.Instant;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * The Week 6 admin API: tenants, API keys, model versions, and usage --
 * exactly the four read-mostly areas docs/PLAN.md calls out for the
 * admin-ui to have something to call. Gated by AdminAuthFilter (HTTP
 * Basic, /api/admin/** only), not tenant API keys.
 */
@RestController
@RequestMapping("/api/admin")
public class AdminController {

    // Must match ApiKeyAuthFilter.PREFIX_LENGTH -- the prefix is what the
    // auth filter's indexed lookup narrows on, so a key minted here has to
    // use the same slice length as one seeded via SQL.
    private static final int KEY_PREFIX_LENGTH = 12;

    private final TenantRepository tenantRepository;
    private final ApiKeyRepository apiKeyRepository;
    private final ModelVersionRepository modelVersionRepository;
    private final UsageQueryService usageQueryService;

    public AdminController(
            TenantRepository tenantRepository,
            ApiKeyRepository apiKeyRepository,
            ModelVersionRepository modelVersionRepository,
            UsageQueryService usageQueryService) {
        this.tenantRepository = tenantRepository;
        this.apiKeyRepository = apiKeyRepository;
        this.modelVersionRepository = modelVersionRepository;
        this.usageQueryService = usageQueryService;
    }

    // --- Tenants ---------------------------------------------------------

    @GetMapping("/tenants")
    public Flux<TenantDto> listTenants() {
        return tenantRepository.findAll().map(TenantDto::from);
    }

    @PostMapping("/tenants")
    public Mono<TenantDto> createTenant(@RequestBody CreateTenantRequest request) {
        Tenant tenant =
                new Tenant(null, request.name(), request.tier() != null ? request.tier() : "free", Instant.now());
        return tenantRepository.save(tenant).map(TenantDto::from);
    }

    // --- API keys ----------------------------------------------------------

    @GetMapping("/tenants/{tenantId}/keys")
    public Flux<ApiKeyDto> listKeys(@PathVariable Long tenantId) {
        return apiKeyRepository.findByTenantId(tenantId).map(ApiKeyDto::from);
    }

    @PostMapping("/tenants/{tenantId}/keys")
    public Mono<CreateApiKeyResponse> createKey(@PathVariable Long tenantId) {
        String plaintextKey = ApiKeyGenerator.generate();
        String prefix = plaintextKey.substring(0, KEY_PREFIX_LENGTH);
        String hash = ApiKeyHasher.sha256Hex(plaintextKey);
        ApiKey apiKey = new ApiKey(null, tenantId, prefix, hash, null, Instant.now());
        return apiKeyRepository
                .save(apiKey)
                .map(saved -> new CreateApiKeyResponse(saved.id(), plaintextKey, prefix));
    }

    @PostMapping("/keys/{keyId}/revoke")
    public Mono<ResponseEntity<ApiKeyDto>> revokeKey(@PathVariable Long keyId) {
        return apiKeyRepository
                .findById(keyId)
                .flatMap(
                        existing ->
                                apiKeyRepository.save(
                                        new ApiKey(
                                                existing.id(),
                                                existing.tenantId(),
                                                existing.keyPrefix(),
                                                existing.keyHash(),
                                                Instant.now(),
                                                existing.createdAt())))
                .map(saved -> ResponseEntity.ok(ApiKeyDto.from(saved)))
                .defaultIfEmpty(ResponseEntity.status(HttpStatus.NOT_FOUND).build());
    }

    // --- Model versions ------------------------------------------------

    @GetMapping("/model-versions")
    public Flux<ModelVersionDto> listModelVersions() {
        return modelVersionRepository.findAll().map(ModelVersionDto::from);
    }

    @PostMapping("/model-versions")
    public Mono<ModelVersionDto> createModelVersion(@RequestBody CreateModelVersionRequest request) {
        Mono<Void> clearExistingDefault =
                request.isDefaultOrFalse()
                        ? modelVersionRepository.clearDefaultForFamily(request.family()).then()
                        : Mono.empty();
        ModelVersion modelVersion =
                new ModelVersion(
                        null,
                        request.alias(),
                        request.family(),
                        request.workerPool(),
                        "active",
                        request.isDefaultOrFalse(),
                        request.weightOrDefault(),
                        Instant.now());
        return clearExistingDefault.then(modelVersionRepository.save(modelVersion)).map(ModelVersionDto::from);
    }

    @PatchMapping("/model-versions/{id}")
    public Mono<ResponseEntity<ModelVersionDto>> updateModelVersion(
            @PathVariable Long id, @RequestBody UpdateModelVersionRequest request) {
        return modelVersionRepository
                .findById(id)
                .flatMap(
                        existing -> {
                            boolean newIsDefault =
                                    request.isDefault() != null ? request.isDefault() : existing.isDefault();
                            String newStatus = request.status() != null ? request.status() : existing.status();
                            Mono<Void> clearExistingDefault =
                                    newIsDefault && !existing.isDefault()
                                            ? modelVersionRepository.clearDefaultForFamily(existing.family()).then()
                                            : Mono.empty();
                            ModelVersion updated =
                                    new ModelVersion(
                                            existing.id(),
                                            existing.alias(),
                                            existing.family(),
                                            existing.workerPool(),
                                            newStatus,
                                            newIsDefault,
                                            existing.weight(),
                                            existing.createdAt());
                            return clearExistingDefault.then(modelVersionRepository.save(updated));
                        })
                .map(saved -> ResponseEntity.ok(ModelVersionDto.from(saved)))
                .defaultIfEmpty(ResponseEntity.status(HttpStatus.NOT_FOUND).build());
    }

    // --- Usage -----------------------------------------------------------

    @GetMapping("/usage")
    public Flux<UsageSummaryDto> usage() {
        return usageQueryService.usageSummary();
    }
}

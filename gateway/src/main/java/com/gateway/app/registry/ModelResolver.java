package com.gateway.app.registry;

import com.gateway.app.entity.ModelVersion;
import com.gateway.app.repository.ModelVersionRepository;
import java.util.List;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * Resolves a caller-supplied model name to a concrete worker-pool base URL.
 *
 * Version pinning: an exact alias match (e.g. "clinc150-intent-v1") wins
 * immediately, bypassing both A/B and shadow mode below. Otherwise the name
 * is treated as a family (e.g. "clinc150-intent") and resolves via:
 *
 * - A/B splits: every "active"-status member of the family is a candidate.
 *   A single candidate always wins (the common case, and the original
 *   is_default-only behavior). Multiple candidates split traffic by weight
 *   via ABSplitSelector, keyed by tenant ID so a given tenant is sticky to
 *   one version rather than flapping between variants request to request.
 * - Shadow mode: any "shadow"-status members of the family are surfaced on
 *   ResolvedModel.shadows() for the caller to optionally mirror traffic to
 *   (see ShadowTrafficService) -- never selected as the primary response.
 */
@Service
public class ModelResolver {

    private static final String STATUS_ACTIVE = "active";
    private static final String STATUS_SHADOW = "shadow";

    private final ModelVersionRepository modelVersionRepository;
    private final WorkerPoolsProperties workerPools;

    public ModelResolver(ModelVersionRepository modelVersionRepository, WorkerPoolsProperties workerPools) {
        this.modelVersionRepository = modelVersionRepository;
        this.workerPools = workerPools;
    }

    public Mono<ResolvedModel> resolve(String requestedModel, Long tenantId) {
        return modelVersionRepository
                .findByAlias(requestedModel)
                .map(pinned -> toResolvedModel(pinned, List.of()))
                .switchIfEmpty(resolveFamily(requestedModel, tenantId));
    }

    private Mono<ResolvedModel> resolveFamily(String family, Long tenantId) {
        return modelVersionRepository
                .findByFamilyAndStatus(family, STATUS_ACTIVE)
                .collectList()
                .flatMap(
                        activeCandidates -> {
                            if (activeCandidates.isEmpty()) {
                                return Mono.<ResolvedModel>error(new ModelNotFoundException(family));
                            }
                            ModelVersion chosen =
                                    activeCandidates.size() == 1
                                            ? activeCandidates.get(0)
                                            : ABSplitSelector.choose(activeCandidates, tenantId);
                            return modelVersionRepository
                                    .findByFamilyAndStatus(family, STATUS_SHADOW)
                                    .collectList()
                                    .map(shadowVersions -> toResolvedModel(chosen, shadowVersions));
                        });
    }

    private ResolvedModel toResolvedModel(ModelVersion modelVersion, List<ModelVersion> shadowVersions) {
        String baseUrl = baseUrlFor(modelVersion);
        List<ShadowTarget> shadows =
                shadowVersions.stream().map(shadow -> new ShadowTarget(shadow.alias(), baseUrlFor(shadow))).toList();
        return new ResolvedModel(modelVersion.alias(), modelVersion.workerPool(), baseUrl, shadows);
    }

    private String baseUrlFor(ModelVersion modelVersion) {
        String baseUrl = workerPools.workerPools().get(modelVersion.workerPool());
        if (baseUrl == null) {
            throw new WorkerPoolNotConfiguredException(modelVersion.workerPool());
        }
        return baseUrl;
    }
}

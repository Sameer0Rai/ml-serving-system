package com.gateway.app.repository;

import com.gateway.app.entity.ModelVersion;
import org.springframework.data.r2dbc.repository.Modifying;
import org.springframework.data.r2dbc.repository.Query;
import org.springframework.data.repository.reactive.ReactiveCrudRepository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

public interface ModelVersionRepository extends ReactiveCrudRepository<ModelVersion, Long> {
    Mono<ModelVersion> findByAlias(String alias);

    /**
     * Backs both A/B routing ("active") and shadow-mode dispatch ("shadow")
     * -- see ModelResolver. A family with exactly one "active" row behaves
     * exactly as before (that row always wins); more than one splits
     * traffic by weight via ABSplitSelector.
     */
    Flux<ModelVersion> findByFamilyAndStatus(String family, String status);

    /**
     * Used before setting a new default so the admin API can swap the
     * "is_default" flag within a family without violating
     * idx_model_versions_family_default (the partial unique index that
     * enforces at most one default per family).
     */
    @Modifying
    @Query("UPDATE model_versions SET is_default = false WHERE family = :family AND is_default = true")
    Mono<Integer> clearDefaultForFamily(String family);
}

package com.gateway.app.repository;

import com.gateway.app.entity.ApiKey;
import org.springframework.data.repository.reactive.ReactiveCrudRepository;
import reactor.core.publisher.Flux;

public interface ApiKeyRepository extends ReactiveCrudRepository<ApiKey, Long> {
    Flux<ApiKey> findByKeyPrefix(String keyPrefix);

    Flux<ApiKey> findByTenantId(Long tenantId);
}

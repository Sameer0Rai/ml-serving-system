package com.gateway.app.repository;

import com.gateway.app.entity.Tenant;
import org.springframework.data.repository.reactive.ReactiveCrudRepository;

public interface TenantRepository extends ReactiveCrudRepository<Tenant, Long> {}

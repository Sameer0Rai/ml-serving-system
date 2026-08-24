package com.gateway.app.repository;

import com.gateway.app.entity.RequestLog;
import org.springframework.data.repository.reactive.ReactiveCrudRepository;

public interface RequestLogRepository extends ReactiveCrudRepository<RequestLog, Long> {}

package com.gateway.app.adminapi;

import com.gateway.app.adminapi.dto.UsageSummaryDto;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

/**
 * Runs the usage-aggregation query directly against DatabaseClient rather
 * than an interface projection on RequestLogRepository -- an
 * interface-projection @Query here was silently binding most columns to
 * null (AopInvocationException on the primitive-typed count, and even
 * after switching to boxed types, most fields still came back null
 * despite the join legitimately having rows) for reasons not worth
 * chasing further; row.get(columnLabel, Type) is a direct, unambiguous
 * mapping with no reflection-based binding to go wrong.
 */
@Service
public class UsageQueryService {

    private static final String QUERY =
            """
            SELECT rl.tenant_id AS tenant_id, t.name AS tenant_name,
                   COUNT(*) AS total_requests,
                   AVG(rl.latency_ms) AS avg_latency_ms,
                   AVG(CASE WHEN rl.cache_hit THEN 1.0 ELSE 0.0 END) AS cache_hit_rate,
                   AVG(CASE WHEN rl.status_code >= 400 THEN 1.0 ELSE 0.0 END) AS error_rate,
                   AVG(CASE WHEN rl.degraded THEN 1.0 ELSE 0.0 END) AS degraded_rate
            FROM request_logs rl
            JOIN tenants t ON t.id = rl.tenant_id
            GROUP BY rl.tenant_id, t.name
            ORDER BY total_requests DESC
            """;

    private final DatabaseClient databaseClient;

    public UsageQueryService(DatabaseClient databaseClient) {
        this.databaseClient = databaseClient;
    }

    public Flux<UsageSummaryDto> usageSummary() {
        return databaseClient
                .sql(QUERY)
                .map(
                        (row, metadata) ->
                                new UsageSummaryDto(
                                        row.get("tenant_id", Long.class),
                                        row.get("tenant_name", String.class),
                                        row.get("total_requests", Long.class),
                                        row.get("avg_latency_ms", Double.class),
                                        row.get("cache_hit_rate", Double.class),
                                        row.get("error_rate", Double.class),
                                        row.get("degraded_rate", Double.class)))
                .all();
    }
}

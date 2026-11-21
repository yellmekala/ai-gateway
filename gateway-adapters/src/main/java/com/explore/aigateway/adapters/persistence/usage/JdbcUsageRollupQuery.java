// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.persistence.usage;

import com.explore.aigateway.core.usage.UsageRollupQuery;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

/**
 * Rollups as a {@code GROUP BY} over the ledger (plan 8.2). The tenant is a bind parameter in the WHERE clause, so
 * a query can only ever see one tenant; the time range lets the planner prune ledger partitions and use
 * {@code idx_ledger_tenant_time}.
 * <p>
 * Buckets are UTC. {@code date_trunc} on a {@code timestamptz} would truncate in the session time zone, so the
 * value is converted to UTC first and back after: a bucket boundary does not move with a server's locale.
 */
@Component
public class JdbcUsageRollupQuery implements UsageRollupQuery {

    private final JdbcClient jdbc;

    public JdbcUsageRollupQuery(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
    }

    @Override
    public List<Bucket> rollup(String tenantId, Instant from, Instant to, Granularity granularity) {
        String unit = granularity == Granularity.HOUR ? "hour" : "day";
        return jdbc.sql("""
                        SELECT date_trunc('%s', created_at AT TIME ZONE 'UTC') AT TIME ZONE 'UTC' AS bucket_start,
                               coalesce(model_key, '')                                         AS model_key,
                               status,
                               count(*)                                                        AS calls,
                               coalesce(sum(input_tokens), 0)                                  AS input_tokens,
                               coalesce(sum(output_tokens), 0)                                 AS output_tokens,
                               coalesce(sum(actual_cost_usd), 0)                               AS actual_cost_usd,
                               count(*) FILTER (WHERE usage_source = 'ESTIMATED'
                                                  AND (input_tokens IS NOT NULL OR output_tokens IS NOT NULL))
                                                                                               AS estimated_calls
                          FROM invocation_ledger
                         WHERE tenant_id = :tenantId
                           AND created_at >= :from AND created_at < :to
                         GROUP BY 1, 2, 3
                         ORDER BY 1, 2, 3
                        """.formatted(unit))
                .param("tenantId", tenantId)
                .param("from", from.atOffset(ZoneOffset.UTC))
                .param("to", to.atOffset(ZoneOffset.UTC))
                .query((rs, n) -> new Bucket(rs.getTimestamp("bucket_start").toInstant(), rs.getString("model_key"),
                        rs.getString("status"), rs.getLong("calls"), rs.getLong("input_tokens"),
                        rs.getLong("output_tokens"), scale(rs.getBigDecimal("actual_cost_usd")),
                        rs.getLong("estimated_calls")))
                .list();
    }

    private static BigDecimal scale(BigDecimal value) {
        return value.setScale(8, java.math.RoundingMode.UNNECESSARY);
    }
}

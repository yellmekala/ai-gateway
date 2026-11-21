// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.aggregator.rollup;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

/**
 * Reads the aggregator's rollups, tenant-scoped in the method signature like every read in this system. Hourly
 * buckets are stored; a daily view sums them.
 */
@Component
public class RollupQuery {

    public enum Granularity { HOUR, DAY }

    /** Same fields as the gateway's ledger rollup, so the two compare row for row. */
    public record Bucket(Instant bucketStart, String modelKey, String status, long calls, long inputTokens,
                         long outputTokens, BigDecimal actualCostUsd, long estimatedCalls) {
    }

    private final JdbcClient jdbc;

    public RollupQuery(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<Bucket> rollup(String tenantId, Instant from, Instant to, Granularity granularity) {
        String unit = granularity == Granularity.HOUR ? "hour" : "day";
        return jdbc.sql("""
                        SELECT date_trunc('%s', bucket_start AT TIME ZONE 'UTC') AT TIME ZONE 'UTC' AS bucket_start,
                               model_key, status, sum(calls) AS calls, sum(input_tokens) AS input_tokens,
                               sum(output_tokens) AS output_tokens, sum(actual_cost_usd) AS actual_cost_usd,
                               sum(estimated_calls) AS estimated_calls
                          FROM usage_agg.usage_rollup
                         WHERE tenant_id = :tenantId AND bucket_start >= :from AND bucket_start < :to
                         GROUP BY 1, 2, 3
                         ORDER BY 1, 2, 3
                        """.formatted(unit))
                .param("tenantId", tenantId)
                .param("from", from.atOffset(ZoneOffset.UTC))
                .param("to", to.atOffset(ZoneOffset.UTC))
                .query((rs, n) -> new Bucket(rs.getTimestamp("bucket_start").toInstant(), rs.getString("model_key"),
                        rs.getString("status"), rs.getLong("calls"), rs.getLong("input_tokens"),
                        rs.getLong("output_tokens"), rs.getBigDecimal("actual_cost_usd").setScale(8),
                        rs.getLong("estimated_calls")))
                .list();
    }
}

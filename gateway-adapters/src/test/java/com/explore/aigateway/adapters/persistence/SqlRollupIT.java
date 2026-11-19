// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.persistence;

import com.explore.aigateway.adapters.persistence.usage.JdbcUsageRollupQuery;
import com.explore.aigateway.adapters.support.AbstractIT;
import com.explore.aigateway.core.usage.UsageRollupQuery;
import com.explore.aigateway.core.usage.UsageRollupQuery.Bucket;
import com.explore.aigateway.core.usage.UsageRollupQuery.Granularity;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 8.2: usage rolled up from the ledger with SQL, no broker. Useful on its own, and the reference the
 * aggregator's rollups are reconciled against in the Phase 8 demo. Rows are written on the 15th of the current
 * month, which always has a partition (V1 creates the current month and three ahead).
 */
@DisplayName("SQL rollups over the ledger (plan 8.2)")
class SqlRollupIT extends AbstractIT {

    private static JdbcTemplate jdbc;
    private static UsageRollupQuery rollups;
    private static final Instant DAY = YearMonth.now(ZoneOffset.UTC).atDay(15).atStartOfDay(ZoneOffset.UTC).toInstant();

    @BeforeAll
    static void migrate() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl(postgresJdbcUrl() + "&currentSchema=rollup_it");
        ds.setUser(postgresUsername());
        ds.setPassword(postgresPassword());
        Flyway.configure().dataSource(ds).schemas("rollup_it").load().migrate();
        jdbc = new JdbcTemplate(ds);
        rollups = new JdbcUsageRollupQuery(ds);
    }

    private static void row(String tenant, Instant at, String model, String status, Integer in, Integer out,
                            String cost, String usageSource) {
        jdbc.update("""
                        INSERT INTO invocation_ledger (id, tenant_id, subject, correlation_id, task_class, status,
                            model_key, provider, policy_version, input_tokens, output_tokens, usage_source,
                            actual_cost_usd, gateway_latency_ms, execution_certainty, retention_class, created_at)
                        VALUES (?, ?, 'subject', ?, 'SUMMARY', ?, ?, 'STUB', 'p1', ?, ?, ?, ?, 5, 'EXECUTED',
                            'STANDARD', ?)
                        """, UUID.randomUUID(), tenant, UUID.randomUUID(), status, model, in, out, usageSource,
                cost == null ? null : new BigDecimal(cost), Timestamp.from(at));
    }

    @Test
    @DisplayName("hourly buckets per model and status: counts, tokens, actual cost, and how many are estimates")
    void hourlyBuckets() {
        String tenant = "rollup-" + UUID.randomUUID();
        Instant nine = DAY.plusSeconds(9 * 3600);
        row(tenant, nine.plusSeconds(60), "m-a", "OK", 10, 5, "0.00010000", "PROVIDER_REPORTED");
        row(tenant, nine.plusSeconds(3000), "m-a", "OK", 20, 7, "0.00020000", "PROVIDER_REPORTED");
        row(tenant, nine.plusSeconds(3500), "m-a", "PARTIAL_STREAM", 30, 11, "0.00005000", "ESTIMATED");
        row(tenant, nine.plusSeconds(3600 + 5), "m-a", "OK", 1, 1, "0.00000100", "PROVIDER_REPORTED");
        row(tenant, nine.plusSeconds(120), null, "RISK_BLOCKED", null, null, null, "ESTIMATED");

        List<Bucket> buckets = rollups.rollup(tenant, DAY, DAY.plusSeconds(86400), Granularity.HOUR);

        assertEquals(List.of(
                new Bucket(nine, "", "RISK_BLOCKED", 1, 0, 0, new BigDecimal("0.00000000"), 0),
                new Bucket(nine, "m-a", "OK", 2, 30, 12, new BigDecimal("0.00030000"), 0),
                new Bucket(nine, "m-a", "PARTIAL_STREAM", 1, 30, 11, new BigDecimal("0.00005000"), 1),
                new Bucket(nine.plusSeconds(3600), "m-a", "OK", 1, 1, 1, new BigDecimal("0.00000100"), 0)),
                buckets);
    }

    @Test
    @DisplayName("daily buckets sum the hours; the range is half-open")
    void dailyAndRange() {
        String tenant = "rollup-" + UUID.randomUUID();
        row(tenant, DAY.plusSeconds(3600), "m-a", "OK", 10, 5, "0.00010000", "PROVIDER_REPORTED");
        row(tenant, DAY.plusSeconds(20 * 3600), "m-a", "OK", 10, 5, "0.00010000", "PROVIDER_REPORTED");
        row(tenant, DAY.plusSeconds(86400), "m-a", "OK", 99, 99, "0.99000000", "PROVIDER_REPORTED");

        List<Bucket> day = rollups.rollup(tenant, DAY, DAY.plusSeconds(86400), Granularity.DAY);
        assertEquals(1, day.size(), "the row at exactly the end of the range belongs to the next day");
        assertEquals(DAY, day.get(0).bucketStart());
        assertEquals(2, day.get(0).calls());
        assertEquals(new BigDecimal("0.00020000"), day.get(0).actualCostUsd());
    }

    @Test
    @DisplayName("tenant-scoped: another tenant's rows are invisible")
    void tenantScoped() {
        String mine = "rollup-" + UUID.randomUUID();
        String theirs = "rollup-" + UUID.randomUUID();
        row(theirs, DAY.plusSeconds(3600), "m-a", "OK", 10, 5, "0.00010000", "PROVIDER_REPORTED");

        assertTrue(rollups.rollup(mine, DAY, DAY.plusSeconds(86400), Granularity.HOUR).isEmpty());
        assertEquals(1, rollups.rollup(theirs, DAY, DAY.plusSeconds(86400), Granularity.HOUR).size());
    }
}

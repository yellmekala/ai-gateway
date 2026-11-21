// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.persistence;

import com.explore.aigateway.adapters.persistence.partition.LedgerPartitionMaintenance;
import com.explore.aigateway.adapters.support.AbstractIT;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 1.2. Runs the real V1 migration, then the maintenance job, against Postgres.
 * <p>
 * Uses a separate schema so it never collides with the other ITs sharing the singleton container.
 */
@DisplayName("Ledger partition maintenance (plan 1.2)")
class PartitionMaintenanceIT extends AbstractIT {

    private static DataSource dataSource;

    @BeforeAll
    static void migrate() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl(postgresJdbcUrl() + "&currentSchema=partition_it");
        ds.setUser(postgresUsername());
        ds.setPassword(postgresPassword());
        Flyway.configure().dataSource(ds).schemas("partition_it").load().migrate();
        dataSource = ds;
    }

    @Test
    @DisplayName("V1 bootstraps the current month plus three ahead")
    void migrationBootstrapsHorizon() {
        var job = new LedgerPartitionMaintenance(dataSource, Clock.systemUTC(), 3);
        assertTrue(job.horizonMonths() >= 4, "expected at least four months of partitions");
    }

    @Test
    @DisplayName("a clock six months on creates the missing partitions and is idempotent")
    void createsMissingPartitionsIdempotently() {
        Clock later = Clock.fixed(Instant.now().plusSeconds(200L * 24 * 3600), ZoneOffset.UTC);
        var job = new LedgerPartitionMaintenance(dataSource, later, 3);

        List<String> first = job.ensureFuturePartitions();
        List<String> second = job.ensureFuturePartitions();

        assertTrue(!first.isEmpty(), "expected new partitions for a clock six months ahead");
        assertEquals(List.of(), second, "second run must create nothing");
        assertTrue(job.horizonMonths() >= 4);
    }

    @Test
    @DisplayName("UPDATE and DELETE on the ledger are no-ops")
    void ledgerIsAppendOnly() throws Exception {
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
            s.execute("""
                    INSERT INTO invocation_ledger (id, tenant_id, subject, correlation_id, task_class, status,
                        policy_version, usage_source, gateway_latency_ms, execution_certainty, retention_class, created_at)
                    VALUES (gen_random_uuid(), 't-append', 'u', gen_random_uuid(), 'SUMMARY', 'OK',
                        'p1', 'ESTIMATED', 1, 'EXECUTED', 'STANDARD', now())
                    """);
            s.execute("UPDATE invocation_ledger SET status = 'NOT_SENT' WHERE tenant_id = 't-append'");
            s.execute("DELETE FROM invocation_ledger WHERE tenant_id = 't-append'");
            try (ResultSet rs = s.executeQuery(
                    "SELECT count(*), min(status) FROM invocation_ledger WHERE tenant_id = 't-append'")) {
                rs.next();
                assertEquals(1, rs.getInt(1));
                assertEquals("OK", rs.getString(2));
            }
        }
    }
}

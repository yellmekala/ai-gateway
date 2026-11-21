// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.persistence;

import com.explore.aigateway.adapters.persistence.agent.JdbcAgentRunStore;
import com.explore.aigateway.adapters.support.AbstractIT;
import com.explore.aigateway.core.tools.AgentRunLimits;
import com.explore.aigateway.core.tools.AgentRunStore;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * D1.3.1 against real Postgres: the agent run counters admit steps up to the limit under concurrency, refuse past
 * the token budget, are tenant-scoped, and the V14 ledger constraints refuse anything but identifiers in the tool
 * columns.
 */
@DisplayName("Agent run counters and the V14 tool columns in Postgres (D1.3.1)")
class AgentRunStoreIT extends AbstractIT {

    private static PGSimpleDataSource dataSource;
    private static JdbcAgentRunStore store;

    @BeforeAll
    static void migrate() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl(postgresJdbcUrl() + "&currentSchema=agent_run_it");
        ds.setUser(postgresUsername());
        ds.setPassword(postgresPassword());
        Flyway.configure().dataSource(ds).schemas("agent_run_it").load().migrate();
        dataSource = ds;
        store = new JdbcAgentRunStore(ds);
    }

    private static String run() {
        return "run-" + UUID.randomUUID();
    }

    @Test
    @DisplayName("twenty concurrent steps against a limit of 12 admit exactly 12")
    void concurrentStepsNeverPassTheLimit() throws Exception {
        String run = run();
        AgentRunLimits limits = new AgentRunLimits(12, 1_000_000);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Callable<AgentRunStore.Admission>> attempts = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                attempts.add(() -> store.admitStep("tenant-a", run, limits, Instant.now()));
            }
            int admitted = 0;
            for (Future<AgentRunStore.Admission> f : pool.invokeAll(attempts)) {
                if (f.get() instanceof AgentRunStore.Admission.Admitted) {
                    admitted++;
                }
            }
            assertEquals(12, admitted);
        } finally {
            pool.shutdownNow();
        }
        AgentRunStore.Admission next = store.admitStep("tenant-a", run, limits, Instant.now());
        assertEquals("STEPS", ((AgentRunStore.Admission.Refused) next).limit());
        assertEquals(12, next.usage().steps());
        assertInstanceOf(AgentRunStore.Admission.Admitted.class,
                store.admitStep("tenant-b", run, limits, Instant.now()), "the same run id in another tenant is another run");
    }

    @Test
    @DisplayName("tokens: a run past its token budget is refused TOKENS; a returned step is given back")
    void tokenBudgetAndReturnedStep() {
        String run = run();
        AgentRunLimits limits = new AgentRunLimits(12, 500);
        assertInstanceOf(AgentRunStore.Admission.Admitted.class, store.admitStep("tenant-a", run, limits, Instant.now()));
        store.returnStep("tenant-a", run, Instant.now());
        AgentRunStore.Admission again = store.admitStep("tenant-a", run, limits, Instant.now());
        assertEquals(1, again.usage().steps(), "the returned step was not counted");

        store.addTokens("tenant-a", run, 620, Instant.now());
        AgentRunStore.Admission refused = store.admitStep("tenant-a", run, limits, Instant.now());
        assertEquals("TOKENS", ((AgentRunStore.Admission.Refused) refused).limit());
        assertEquals(620, refused.usage().tokens());
        assertEquals(1, refused.usage().steps(), "a refused step is not counted");
    }

    @Test
    @DisplayName("the ledger's tool columns accept identifiers only; the run id must match the header pattern")
    void ledgerToolColumnsRefuseFreeText() throws SQLException {
        String insert = """
                INSERT INTO invocation_ledger (id, tenant_id, subject, correlation_id, task_class, status,
                    policy_version, usage_source, gateway_latency_ms, execution_certainty, retention_class, created_at,
                    agent_run_id, tools_offered, tools_offered_count, tools_called, tool_calls_count, finish_reason)
                VALUES (gen_random_uuid(), 't', 's', gen_random_uuid(), 'AGENT_TOOL_STEP', 'OK', 'p1', 'ESTIMATED', 1,
                    'EXECUTED', 'STANDARD', now(), %s, %s, 1, %s, 1, %s)
                """;
        exec(insert.formatted("'run-00000001'", "'queryPrometheus'", "'queryPrometheus'", "'TOOL_CALLS'"));
        assertThrows(SQLException.class, () -> exec(insert.formatted("'run-00000001'",
                "'rate(http_requests_total[5m])'", "NULL", "'STOP'")), "free text in tools_offered");
        assertThrows(SQLException.class, () -> exec(insert.formatted("'run-00000001'", "'a'",
                "'the result was 4111 1111'", "'STOP'")), "free text in tools_called");
        assertThrows(SQLException.class, () -> exec(insert.formatted("'not a run id'", "'a'", "NULL", "'STOP'")));
        assertThrows(SQLException.class, () -> exec(insert.formatted("NULL", "'a'", "NULL", "'DONE'")));
    }

    private static void exec(String sql) throws SQLException {
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
            s.execute(sql);
        }
    }
}

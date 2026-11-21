// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.budget;

import com.explore.aigateway.adapters.redis.RedisBudgetProjection;
import com.explore.aigateway.adapters.redis.RedisConnector;
import com.explore.aigateway.api.support.AbstractApiIT;
import com.explore.aigateway.api.support.TestTokens;
import com.explore.aigateway.core.budget.BudgetProjection;
import com.explore.aigateway.core.budget.BudgetReconciler;
import com.explore.aigateway.core.budget.BudgetSnapshot;
import com.explore.aigateway.core.budget.ProjectionUnavailableException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * RELEASE-BLOCKING (plan 4.6, FLOWS.md flow 3). When the budget projection fails, the provider is
 * never called: the call is GOVERNANCE_UNAVAILABLE, readiness drops, and a reservation committed in
 * Postgres but never projected is released by the reconciler, because the call never ran.
 * <p>
 * The projection here wraps the real Redis one with a switch, so one test can fail reads (Redis
 * down at eligibility) and another can fail only the write after the Postgres commit, which is the
 * dual-write gap ADR-16 is about.
 */
@Import(ProjectionFailureIT.Switchable.class)
@DisplayName("Projection failure fails closed (plan 4.6, release-blocking)")
class ProjectionFailureIT extends AbstractApiIT {

    @TestConfiguration
    static class Switchable {
        static volatile boolean readsFail;
        static volatile boolean writesFail;

        @Bean
        @Primary
        BudgetProjection switchableProjection(@org.springframework.beans.factory.annotation.Qualifier("budgetRedis")
                                              RedisConnector redis) {
            RedisBudgetProjection real = new RedisBudgetProjection(redis);
            return new BudgetProjection() {
                @Override
                public Optional<BudgetSnapshot> read(String tenantId) {
                    if (readsFail) {
                        throw new ProjectionUnavailableException("switched off", null);
                    }
                    return real.read(tenantId);
                }

                @Override
                public boolean write(BudgetSnapshot snapshot) {
                    if (readsFail || writesFail) {
                        throw new ProjectionUnavailableException("switched off", null);
                    }
                    return real.write(snapshot);
                }

                @Override
                public void invalidate(String tenantId) {
                    real.invalidate(tenantId);
                }

                @Override
                public boolean reachable() {
                    return !readsFail && real.reachable();
                }
            };
        }
    }

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private BudgetReconciler reconciler;

    @AfterEach
    void restore() {
        Switchable.readsFail = false;
        Switchable.writesFail = false;
    }

    @Test
    @DisplayName("Redis down: GOVERNANCE_UNAVAILABLE, no reservation, no provider call, readiness DOWN")
    void projectionDownFailsClosed() {
        String tenant = "tenant-gov-" + UUID.randomUUID();
        Switchable.readsFail = true;

        Reply reply = chat(TestTokens.consumer(tenant), "k-" + UUID.randomUUID(), chatBody("hello"));
        assertEquals(503, reply.status());
        assertEquals("GOVERNANCE_UNAVAILABLE", reply.text("code"));

        Map<String, Object> row = jdbc.queryForMap("""
                SELECT status, execution_certainty, provider_latency_ms, actual_cost_usd FROM invocation_ledger
                 WHERE tenant_id = ?""", tenant);
        assertEquals("GOVERNANCE_UNAVAILABLE", row.get("status"));
        assertEquals("NOT_EXECUTED", row.get("execution_certainty"));
        assertNull(row.get("provider_latency_ms"), "the provider was never called");
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM budget_reservation WHERE tenant_id = ?",
                Integer.class, tenant));

        Reply ready = get("/actuator/health/readiness", null);
        assertEquals(503, ready.status());
        assertEquals("DOWN", ready.body().get("components").get("budget").get("status").asText());
    }

    @Test
    @DisplayName("projection write fails after the Postgres commit: no call, then the reconciler releases it")
    void unprojectedReservationIsReleased() {
        String tenant = "tenant-gap-" + UUID.randomUUID();
        chat(TestTokens.consumer(tenant), "k-" + UUID.randomUUID(), chatBody("warm the projection"));
        Switchable.writesFail = true;

        Reply reply = chat(TestTokens.consumer(tenant), "k-" + UUID.randomUUID(), chatBody("second call"));
        assertEquals(503, reply.status());
        assertEquals("GOVERNANCE_UNAVAILABLE", reply.text("code"));

        Map<String, Object> stranded = jdbc.queryForMap("""
                SELECT r.id, r.state, r.projected_to_cache FROM budget_reservation r
                  JOIN invocation_ledger l ON l.reservation_id = r.id
                 WHERE r.tenant_id = ? AND l.status = 'GOVERNANCE_UNAVAILABLE'""", tenant);
        assertEquals("RESERVED", stranded.get("state"), "committed in Postgres");
        assertEquals(Boolean.FALSE, stranded.get("projected_to_cache"), "never projected, so never spent against");

        Switchable.writesFail = false;
        reconciler.run(Instant.now().plus(Duration.ofMinutes(1)));

        assertEquals("RELEASED", jdbc.queryForObject("SELECT state FROM budget_reservation WHERE id = ?",
                String.class, stranded.get("id")));
        assertEquals(0L, jdbc.queryForObject("""
                SELECT active_reserved_tokens FROM budget_window_usage WHERE tenant_id = ?""", Long.class, tenant));
        assertEquals(1, jdbc.queryForObject("""
                SELECT count(*) FROM audit_event WHERE tenant_id = ? AND action = 'BUDGET_RESERVATION_RELEASED'""",
                Integer.class, tenant));
    }

    @Test
    @DisplayName("an operator's limit change survives an unreachable projection: saved, audited, and said so")
    void limitChangeIsNotUndoneByRedis() {
        String tenant = "tenant-opsdown-" + UUID.randomUUID();
        String operator = TestTokens.token("platform", "ops-1", java.util.List.of("GATEWAY_OPERATOR"));
        Switchable.readsFail = true;

        Reply reply = put("/api/v1/admin/budgets/" + tenant, operator,
                Map.of("tokenLimit", 4321, "windowSeconds", 86400, "enforcement", "HARD_STOP"));

        assertEquals(503, reply.status());
        assertEquals("GOVERNANCE_UNAVAILABLE", reply.text("code"));
        assertEquals(true, reply.text("message").contains("saved and audited"));
        assertEquals(4321L, jdbc.queryForObject("SELECT token_limit FROM budget_limit WHERE tenant_id = ?",
                Long.class, tenant), "the durable change was not rolled back");
        assertEquals(1, jdbc.queryForObject("""
                SELECT count(*) FROM audit_event WHERE tenant_id = ? AND action = 'BUDGET_LIMIT_CHANGED'""",
                Integer.class, tenant));

        Switchable.readsFail = false;
        Reply view = get("/api/v1/admin/budgets/" + tenant, operator);
        assertEquals(200, view.status());
        assertEquals(4321, view.body().get("tokenLimit").asInt(), "visible as soon as Redis is back");
    }
}

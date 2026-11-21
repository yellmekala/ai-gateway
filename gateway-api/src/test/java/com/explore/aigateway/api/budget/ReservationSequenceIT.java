// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.budget;

import com.explore.aigateway.api.support.AbstractApiIT;
import com.explore.aigateway.api.support.TestTokens;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * RELEASE-BLOCKING (plan 4.5, ADR-16). The reservation sequence end to end: Postgres reservation
 * committed and marked projected before the provider ran, settled with the ledger row, Redis
 * projection carrying the settled balance; the operator sets a limit and an exhausted tenant gets 429
 * with the reset time; a cache hit takes no reservation.
 */
@DisplayName("Reservation sequence (plan 4.5, release-blocking)")
class ReservationSequenceIT extends AbstractApiIT {

    @Autowired
    private JdbcTemplate jdbc;

    private static String operator() {
        return TestTokens.token("platform", "ops-1", List.of("GATEWAY_OPERATOR"));
    }

    @Test
    @DisplayName("OK call: reservation projected before the call, settled at actual with the ledger row")
    void reserveProjectSettle() {
        String tenant = "tenant-seq-" + UUID.randomUUID();
        Reply reply = chat(TestTokens.consumer(tenant), "k-" + UUID.randomUUID(), chatBody("settle me"));
        assertEquals(200, reply.status(), () -> "chat failed: " + reply.body());

        Map<String, Object> res = jdbc.queryForMap("""
                SELECT r.id, r.state, r.projected_to_cache, r.estimated_tokens, r.actual_tokens, r.ledger_id,
                       r.reserved_at, l.created_at AS ledger_at, l.reservation_id
                  FROM budget_reservation r JOIN invocation_ledger l ON l.id = r.ledger_id
                 WHERE r.tenant_id = ?
                """, tenant);
        assertEquals("SETTLED", res.get("state"));
        assertEquals(Boolean.TRUE, res.get("projected_to_cache"), "projection landed before the provider call");
        assertEquals(res.get("id"), res.get("reservation_id"), "the ledger row names its reservation");
        assertTrue(((Number) res.get("estimated_tokens")).longValue() > ((Number) res.get("actual_tokens")).longValue(),
                "reserved the ceiling, settled the actual");

        Map<String, Object> window = jdbc.queryForMap("""
                SELECT settled_tokens, active_reserved_tokens, version FROM budget_window_usage WHERE tenant_id = ?
                """, tenant);
        assertEquals(0L, ((Number) window.get("active_reserved_tokens")).longValue(), "nothing left held");
        assertEquals(((Number) res.get("actual_tokens")).longValue(), ((Number) window.get("settled_tokens")).longValue());

        try (var redis = new com.explore.aigateway.adapters.redis.RedisConnector(redisUrl(),
                java.time.Duration.ofSeconds(1))) {
            Map<String, String> projected = redis.strings().hgetall("budget:" + tenant);
            assertEquals(window.get("settled_tokens").toString(), projected.get("settledTokens"));
            assertEquals("0", projected.get("reservedTokens"));
            assertEquals(window.get("version").toString(), projected.get("version"));
        }
    }

    @Test
    @DisplayName("operator sets a limit; the tenant runs out; the next call is 429 with Retry-After and reset time")
    void exhaustedTenantIsBlocked() {
        String tenant = "tenant-limit-" + UUID.randomUUID();
        Reply set = put("/api/v1/admin/budgets/" + tenant, operator(),
                Map.of("tokenLimit", 60, "windowSeconds", 86400, "enforcement", "HARD_STOP"));
        assertEquals(200, set.status(), () -> "admin failed: " + set.body());
        assertEquals(60, set.body().get("tokenLimit").asInt());

        // A settled call gives back what it reserved and keeps only what it used, so a window is
        // spent down call by call. Each call here reserves a dozen or so tokens (a small output
        // ceiling) and settles at the stub's reported usage, at least ten. A 60-token window therefore
        // cannot serve more than six, and must refuse well before the loop ends.
        int served = 0;
        Reply second = null;
        for (int i = 0; i < 20 && second == null; i++) {
            Reply r = chat(TestTokens.consumer(tenant), "k-" + UUID.randomUUID(), Map.of(
                    "taskClass", "SUMMARY",
                    "messages", List.of(Map.of("role", "USER", "content", "call " + i)),
                    "settings", Map.of("maxOutputTokens", 10)));
            if (r.status() == 429) {
                second = r;
            } else {
                assertEquals(200, r.status(), () -> "unexpected: " + r.body());
                served++;
            }
        }
        assertNotNull(second, "a 60-token window must run out within twenty calls");
        assertTrue(served >= 1 && served <= 6, "served " + served + " calls before the limit");
        assertEquals(429, second.status());
        assertEquals("BUDGET_BLOCKED", second.text("code"));
        assertNotNull(second.headers().get("retry-after"));
        Instant reset = Instant.parse(second.text("message").replaceAll(".*resets at (\\S+)\\.$", "$1"));
        assertTrue(reset.isAfter(Instant.now()));

        assertEquals("BUDGET_BLOCKED", jdbc.queryForObject("""
                SELECT status FROM invocation_ledger WHERE tenant_id = ? ORDER BY created_at DESC LIMIT 1
                """, String.class, tenant));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE tenant_id = ? AND action = ?",
                Integer.class, tenant, "BUDGET_LIMIT_CHANGED"));

        Reply view = get("/api/v1/admin/budgets/" + tenant, operator());
        assertEquals(200, view.status());
        assertTrue(view.body().get("settledTokens").asLong() > 0);
    }

    @Test
    @DisplayName("a cache hit costs nothing and takes no reservation")
    void cacheHitTakesNoReservation() {
        String tenant = "tenant-hit-" + UUID.randomUUID();
        chat(TestTokens.consumer(tenant), "k-" + UUID.randomUUID(), chatBody("cached question"));
        Reply hit = chat(TestTokens.consumer(tenant), "k-" + UUID.randomUUID(), chatBody("cached question"));

        assertEquals(200, hit.status());
        assertEquals("CACHE_HIT_EXACT", hit.text("status"));
        assertTrue(List.of("L1", "L2").contains(hit.text("cache")));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM budget_reservation WHERE tenant_id = ?",
                Integer.class, tenant), "only the first call reserved");
        Map<String, Object> row = jdbc.queryForMap("""
                SELECT actual_cost_usd, reservation_id, cache_tier FROM invocation_ledger
                 WHERE tenant_id = ? AND status = 'CACHE_HIT_EXACT'
                """, tenant);
        assertEquals(0, ((java.math.BigDecimal) row.get("actual_cost_usd")).signum());
        assertEquals(null, row.get("reservation_id"));
    }

    @Test
    @DisplayName("consumers cannot reach operator endpoints")
    void operatorOnly() {
        Reply r = get("/api/v1/admin/budgets/tenant-x", TestTokens.consumer("tenant-x"));
        assertEquals(403, r.status());
    }
}

// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.resilience;

import com.explore.aigateway.api.support.AbstractApiIT;
import com.explore.aigateway.api.support.TestTokens;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 4.9. Saturation and failure stay contained:
 * <ul>
 *   <li>A model at its bulkhead limit refuses the overflow as NOT_SENT, and the overflow fails over to
 *       the next model rather than queueing behind the slow one.</li>
 *   <li>An open circuit on one model leaves its sibling on the same provider serving.</li>
 *   <li>One tenant at its concurrency cap is refused without touching other tenants.</li>
 * </ul>
 * The stub's delay directive holds calls open; the bulkhead is 2 and the tenant cap is 2 here.
 */
@DisplayName("Concurrency isolation (plan 4.9)")
class ConcurrencyIsolationIT extends AbstractApiIT {

    @DynamicPropertySource
    static void tight(DynamicPropertyRegistry registry) {
        registry.add("gateway.resilience.bulkhead-max-concurrent", () -> "2");
        registry.add("gateway.resilience.bulkhead-max-wait", () -> "20ms");
        registry.add("gateway.resilience.tenant-max-concurrent", () -> "2");
    }

    @Autowired
    private ModelGuards guards;

    @Autowired
    private JdbcTemplate jdbc;

    @AfterEach
    void closeCircuits() {
        guards.breaker("stub-echo").transitionToClosedState();
        guards.breaker("stub-echo-b").transitionToClosedState();
        guards.breaker("stub-private").transitionToClosedState();
    }

    private List<Reply> concurrently(List<String> tenants, String content) throws Exception {
        List<CompletableFuture<Reply>> calls = new ArrayList<>();
        for (String tenant : tenants) {
            calls.add(CompletableFuture.supplyAsync(() -> chat(TestTokens.consumer(tenant), "k-" + UUID.randomUUID(),
                    chatBody(content + " " + UUID.randomUUID()))));
        }
        List<Reply> replies = new ArrayList<>();
        for (CompletableFuture<Reply> c : calls) {
            replies.add(c.get(30, TimeUnit.SECONDS));
        }
        return replies;
    }

    @Test
    @DisplayName("bulkhead full on the primary: the overflow fails over instead of waiting behind it")
    void overflowFailsOver() throws Exception {
        List<String> tenants = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            tenants.add("tenant-bulk-" + UUID.randomUUID());
        }
        List<Reply> replies = concurrently(tenants, "[[stub:delay=1500]] slow");

        long ok = replies.stream().filter(r -> "OK".equals(r.text("status"))).count();
        long fallback = replies.stream().filter(r -> "FALLBACK_OK".equals(r.text("status"))).count();
        assertEquals(4, ok + fallback, () -> "every call answered: " + replies.stream().map(Reply::body).toList());
        assertTrue(ok <= 2, "the primary never ran more than its bulkhead allows");
        assertTrue(fallback >= 2, "the overflow went to the sibling model");
        assertTrue(jdbc.queryForObject("""
                SELECT count(*) FROM invocation_ledger WHERE status = 'FALLBACK_OK' AND model_key = 'stub-echo-b'
                   AND routing_reason LIKE '%OVERLOADED%' AND tenant_id LIKE 'tenant-bulk-%'""", Integer.class) >= 2);
    }

    @Test
    @DisplayName("open circuit on one model: its sibling keeps serving; both public models open is 503; ready until none can serve")
    void openCircuitIsPerModel() {
        guards.breaker("stub-echo").transitionToForcedOpenState();
        String tenant = "tenant-cb-" + UUID.randomUUID();
        Reply reply = chat(TestTokens.consumer(tenant), "k-" + UUID.randomUUID(), chatBody("route around"));
        assertEquals("FALLBACK_OK", reply.text("status"));
        assertEquals(200, get("/actuator/health/readiness", null).status(), "one model is enough to be ready");

        guards.breaker("stub-echo-b").transitionToForcedOpenState();
        Reply none = chat(TestTokens.consumer(tenant), "k-" + UUID.randomUUID(), chatBody("nowhere to go"));
        assertEquals(503, none.status());
        assertEquals("MODEL_UNAVAILABLE", none.text("code"));
        assertTrue(none.headers().containsKey("retry-after"));
        // Still ready: stub-private (13.2) can take RESTRICTED calls, and it is never a failover target for this
        // PUBLIC call. Readiness means at least one model can take a call, never all (ADR-14).
        assertEquals(200, get("/actuator/health/readiness", null).status(), "the private model can still serve");

        guards.breaker("stub-private").transitionToForcedOpenState();
        assertEquals(503, get("/actuator/health/readiness", null).status(), "no model can take a call");
    }

    @Test
    @DisplayName("tenant cap: the third concurrent call from one tenant is refused; another tenant is unaffected")
    void tenantCapIsPerTenant() throws Exception {
        String busy = "tenant-cap-" + UUID.randomUUID();
        String other = "tenant-calm-" + UUID.randomUUID();
        List<Reply> replies = concurrently(List.of(busy, busy, busy, other), "[[stub:delay=1200]] hold");

        long refused = replies.subList(0, 3).stream()
                .filter(r -> "TENANT_CONCURRENCY_LIMIT".equals(r.text("code"))).count();
        assertEquals(1, refused, () -> replies.stream().map(Reply::body).toList().toString());
        assertEquals(429, replies.subList(0, 3).stream().filter(r -> r.status() == 429).findFirst().orElseThrow()
                .status());
        assertEquals(200, replies.get(3).status(), "the other tenant was not affected");
    }
}

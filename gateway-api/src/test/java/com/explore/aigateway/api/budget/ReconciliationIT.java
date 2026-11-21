// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.budget;

import com.explore.aigateway.adapters.redis.RedisConnector;
import com.explore.aigateway.api.support.AbstractApiIT;
import com.explore.aigateway.api.support.TestTokens;
import com.explore.aigateway.core.budget.BudgetGate;
import com.explore.aigateway.core.budget.BudgetReconciler;
import com.explore.aigateway.core.budget.Reservation;
import com.explore.aigateway.core.idempotency.IdempotencyStore;
import com.explore.aigateway.core.invocation.GenerationSettings;
import com.explore.aigateway.core.invocation.Message;
import com.explore.aigateway.core.invocation.MessageRole;
import com.explore.aigateway.core.invocation.RequestFingerprint;
import com.explore.aigateway.core.invocation.TaskClass;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/**
 * RELEASE-BLOCKING (plan 4.7, FLOWS.md flow 9). What the reconciler does with the states the request
 * path cannot finish:
 * <ul>
 *   <li>The process dies after the gate and before settlement ("kill the app mid-call"): the
 *       reservation is held as unknown, the key is marked unknown, and both are audited. Nothing is
 *       released, because the provider may have run the call.</li>
 *   <li>An unknown outcome past its policy window is settled at the estimate, audited.</li>
 *   <li>The Redis projection is rebuilt from the authoritative rows.</li>
 * </ul>
 */
@DisplayName("Reconciliation (plan 4.7, release-blocking)")
class ReconciliationIT extends AbstractApiIT {

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private BudgetGate gate;

    @Autowired
    private BudgetReconciler reconciler;

    @Autowired
    private IdempotencyStore idempotency;

    @Test
    @DisplayName("killed mid-call: stranded reservation held as unknown, then settled at the estimate")
    void strandedMidCallIsHeldThenSettled() {
        String tenant = "tenant-crash-" + UUID.randomUUID();
        String key = "k-" + UUID.randomUUID();
        Instant now = Instant.now();
        // What a request had done when the process died: claimed the key, passed the gate. The claim
        // carries the fingerprint the real request body produces, so the resubmission below is the same
        // request and reaches the unknown-outcome check rather than the reused-key check.
        // Bound to the subject of TestTokens.consumer(tenant), which sends the resubmission.
        String fingerprint = RequestFingerprint.forCaller("user-" + tenant, RequestFingerprint.of(TaskClass.SUMMARY,
                List.of(new Message(MessageRole.USER, "anything")), GenerationSettings.DEFAULTS));
        idempotency.tryInsert(tenant, key, fingerprint, now, now.plus(Duration.ofHours(24)));
        Reservation r = assertInstanceOf(BudgetGate.Admission.Admitted.class,
                gate.admit(tenant, key, "stub-echo", 4200, new BigDecimal("0.00000000"), now)).reservation();

        reconciler.run(now.plus(Duration.ofMinutes(6)));

        assertEquals("UNKNOWN_OUTCOME", state(r.id()));
        assertEquals("UNKNOWN_OUTCOME", jdbc.queryForObject("""
                SELECT state FROM idempotency_record WHERE tenant_id = ? AND idempotency_key = ?""",
                String.class, tenant, key));
        assertEquals(4200L, reserved(tenant), "capacity still held: the call may have run");
        assertEquals(1, audits(tenant, "BUDGET_RESERVATION_STRANDED"));

        Reply resubmit = chat(TestTokens.consumer(tenant), key, chatBody("anything"));
        assertEquals(409, resubmit.status(), "a stranded key is refused, never blindly re-sent");
        assertEquals("IDEMPOTENCY_UNKNOWN_OUTCOME", resubmit.text("code"));

        reconciler.run(now.plus(Duration.ofHours(25)));

        assertEquals("SETTLED", state(r.id()));
        Map<String, Object> window = jdbc.queryForMap("""
                SELECT settled_tokens, active_reserved_tokens FROM budget_window_usage WHERE tenant_id = ?""", tenant);
        assertEquals(4200L, ((Number) window.get("settled_tokens")).longValue(), "settled at the estimate");
        assertEquals(0L, ((Number) window.get("active_reserved_tokens")).longValue());
        assertEquals(1, audits(tenant, "BUDGET_UNKNOWN_SETTLED_AT_ESTIMATE"));
    }

    @Test
    @DisplayName("a real unknown outcome holds its reservation until the policy window, then settles at estimate")
    void unknownOutcomeFromACall() {
        String tenant = "tenant-unk-" + UUID.randomUUID();
        Reply reply = chat(TestTokens.consumer(tenant), "k-" + UUID.randomUUID(), chatBody("[[stub:fail=UNKNOWN]] x"));
        assertEquals(504, reply.status());
        String id = jdbc.queryForObject("SELECT id::text FROM budget_reservation WHERE tenant_id = ?", String.class,
                tenant);
        assertEquals("UNKNOWN_OUTCOME", state(UUID.fromString(id)));

        reconciler.run(Instant.now().plus(Duration.ofHours(1)));
        assertEquals("UNKNOWN_OUTCOME", state(UUID.fromString(id)), "inside the policy window: still held");

        reconciler.run(Instant.now().plus(Duration.ofHours(25)));
        assertEquals("SETTLED", state(UUID.fromString(id)));
        assertEquals(0L, reserved(tenant));
    }

    @Test
    @DisplayName("a lost projection is rebuilt from Postgres")
    void projectionIsRebuilt() {
        String tenant = "tenant-rebuild-" + UUID.randomUUID();
        chat(TestTokens.consumer(tenant), "k-" + UUID.randomUUID(), chatBody("leave a balance"));
        try (RedisConnector redis = new RedisConnector(redisUrl(), Duration.ofSeconds(1))) {
            redis.strings().del("budget:" + tenant);
            reconciler.run(Instant.now());
            Long settled = jdbc.queryForObject("SELECT settled_tokens FROM budget_window_usage WHERE tenant_id = ?",
                    Long.class, tenant);
            assertEquals(String.valueOf(settled), redis.strings().hget("budget:" + tenant, "settledTokens"));
        }
    }

    @Test
    @DisplayName("a limit change whose projection refresh was lost is applied by the reconciler")
    void lostLimitRefreshIsRepaired() {
        String tenant = "tenant-limitfix-" + UUID.randomUUID();
        Reply set = put("/api/v1/admin/budgets/" + tenant,
                com.explore.aigateway.api.support.TestTokens.token("platform", "ops-1", List.of("GATEWAY_OPERATOR")),
                Map.of("tokenLimit", 5000, "windowSeconds", 86400, "enforcement", "HARD_STOP"));
        assertEquals(200, set.status());
        try (RedisConnector redis = new RedisConnector(redisUrl(), Duration.ofSeconds(1))) {
            assertEquals("5000", redis.strings().hget("budget:" + tenant, "tokenLimit"));

            // The operator's change reached Postgres but its refresh of Redis did not: simulate by
            // changing the row underneath the projection.
            jdbc.update("UPDATE budget_limit SET token_limit = 77777, updated_at = clock_timestamp() "
                    + "+ interval '1 second' WHERE tenant_id = ?", tenant);
            assertEquals("5000", redis.strings().hget("budget:" + tenant, "tokenLimit"), "stale until repaired");

            reconciler.run(Instant.now());

            assertEquals("77777", redis.strings().hget("budget:" + tenant, "tokenLimit"));
        }
    }

    private String state(UUID id) {
        return jdbc.queryForObject("SELECT state FROM budget_reservation WHERE id = ?", String.class, id);
    }

    private long reserved(String tenant) {
        return jdbc.queryForObject("SELECT active_reserved_tokens FROM budget_window_usage WHERE tenant_id = ?",
                Long.class, tenant);
    }

    private int audits(String tenant, String action) {
        return jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE tenant_id = ? AND action = ?",
                Integer.class, tenant, action);
    }
}

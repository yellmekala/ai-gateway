// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.invocation;

import com.explore.aigateway.api.support.AbstractApiIT;
import com.explore.aigateway.api.support.TestTokens;
import com.explore.aigateway.core.outbox.OutboxStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

/**
 * Plan 2.6: the outbox row is written in the ledger's transaction. Proven both ways: the happy
 * path leaves one of each, and a failing outbox insert leaves neither.
 * <p>
 * The spy gives this class its own application context. That is the price of injecting a failure
 * into a real transaction; the alternative, a hand-built transaction in the test, would prove that
 * Spring transactions work rather than that the service uses one.
 */
@DisplayName("Outbox is transactional with the ledger (plan 2.6)")
class OutboxTransactionalIT extends AbstractApiIT {

    @Autowired
    private JdbcTemplate jdbc;

    @MockitoSpyBean
    private OutboxStore outboxStore;

    @AfterEach
    void resetSpy() {
        Mockito.reset(outboxStore);
    }

    @Test
    @DisplayName("one ledger row, one outbox event with the same id, and no prompt text in the payload")
    void ledgerAndOutboxCommitTogether() {
        String tenant = "tenant-outbox-" + UUID.randomUUID();
        String marker = "MARKER-" + UUID.randomUUID();
        Reply reply = chat(TestTokens.consumer(tenant), "k-" + UUID.randomUUID(), chatBody("summarise " + marker));
        assertEquals(200, reply.status());

        Map<String, Object> event = jdbc.queryForMap("""
                SELECT aggregate_id::text AS aggregate_id, topic, event_type, correlation_id::text AS correlation_id,
                       payload::text AS payload, published_at
                  FROM outbox_event WHERE tenant_id = ?
                """, tenant);
        assertEquals(reply.text("invocationId"), event.get("aggregate_id"));
        assertEquals(reply.text("correlationId"), event.get("correlation_id"));
        assertEquals("gateway.calls.v1", event.get("topic"));
        assertEquals("gateway.call.recorded", event.get("event_type"));
        // published_at is deliberately not asserted. KafkaRelayIT runs earlier with the relay on, and Spring caches
        // that context, so its relay can publish this row before the query runs (CI run 43444853256). That the
        // relay is off in the default context is asserted by OutboxAdminIT (relayEnabled=false).
        assertFalse(((String) event.get("payload")).contains(marker), "no prompt text in the event");
        assertFalse(((String) event.get("payload")).contains("summarise"));
    }

    @Test
    @DisplayName("if the outbox insert fails, the ledger row is rolled back with it")
    void outboxFailureRollsBackTheLedgerRow() {
        String tenant = "tenant-outbox-fail-" + UUID.randomUUID();
        doThrow(new IllegalStateException("simulated outbox failure")).when(outboxStore).append(any());

        Reply reply = chat(TestTokens.consumer(tenant), "k-" + UUID.randomUUID(), chatBody("hello"));

        assertEquals(500, reply.status());
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM invocation_ledger WHERE tenant_id = ?",
                Integer.class, tenant));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM outbox_event WHERE tenant_id = ?",
                Integer.class, tenant));
        // The key is left IN_PROGRESS: the call ran but its outcome was not recorded. It expires with the
        // claim TTL; the Phase 4 reconciler is what turns this into a recorded outcome sooner.
        assertEquals("IN_PROGRESS", jdbc.queryForObject(
                "SELECT state FROM idempotency_record WHERE tenant_id = ?", String.class, tenant));
    }
}

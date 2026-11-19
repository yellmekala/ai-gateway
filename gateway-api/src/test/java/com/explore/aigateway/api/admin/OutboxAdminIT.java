// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.admin;

import com.explore.aigateway.api.support.AbstractApiIT;
import com.explore.aigateway.api.support.TestTokens;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 8.5, producer side: a poisoned outbox row stops being retried, is visible to an operator, and is requeued
 * with an audit record. There is no endpoint that deletes one.
 */
@DisplayName("Outbox poison handling for operators (plan 8.5)")
class OutboxAdminIT extends AbstractApiIT {

    private static final String OPERATOR = TestTokens.token("platform", "operator-7", List.of("GATEWAY_OPERATOR"));

    private UUID poisonedRow(String tenant) {
        UUID id = UUID.randomUUID();
        evidenceJdbc.update("""
                        INSERT INTO outbox_event (id, tenant_id, aggregate_type, aggregate_id, topic, event_type,
                            schema_version, payload, created_at, publish_attempts, last_error)
                        VALUES (?, ?, 'invocation', ?, 'gateway.calls.v1', 'gateway.call.recorded', 1, '{}'::jsonb, ?,
                            5, 'RecordTooLargeException')
                        """, id, tenant, UUID.randomUUID(), Timestamp.from(Instant.now()));
        return id;
    }

    @Test
    @DisplayName("an operator sees poisoned rows and requeues one; the requeue is audited with ids and codes only")
    void requeueIsAudited() {
        String tenant = "tenant-poison-" + UUID.randomUUID();
        UUID id = poisonedRow(tenant);

        Reply list = get("/api/v1/admin/outbox/poison?limit=500", OPERATOR);
        assertEquals(200, list.status());
        assertTrue(list.body().toString().contains(id.toString()));

        Reply backlog = get("/api/v1/admin/outbox/backlog", OPERATOR);
        assertEquals(200, backlog.status());
        assertTrue(backlog.body().get("poisoned").asLong() >= 1);
        assertFalse(backlog.body().get("relayEnabled").asBoolean(), "this context runs with no broker");

        Reply requeued = post("/api/v1/admin/outbox/" + id + "/requeue", OPERATOR, Map.of(), "");
        assertEquals(200, requeued.status(), requeued.body().toString());
        assertEquals(tenant, requeued.text("tenantId"));
        assertEquals(5, requeued.body().get("attemptsBefore").asInt());
        assertEquals(0, evidenceJdbc.queryForObject(
                "SELECT publish_attempts FROM outbox_event WHERE id = ?", Integer.class, id));

        Map<String, Object> audit = evidenceJdbc.queryForMap(
                "SELECT actor, action, target_id, details::text AS details FROM audit_event WHERE tenant_id = ?", tenant);
        assertEquals("operator-7", audit.get("actor"));
        assertEquals("OUTBOX_EVENT_REQUEUED", audit.get("action"));
        assertEquals(id.toString(), audit.get("target_id"));
        assertTrue(audit.get("details").toString().contains("RecordTooLargeException"));

        Reply again = post("/api/v1/admin/outbox/" + id + "/requeue", OPERATOR, Map.of(), "");
        assertEquals(404, again.status(), "no longer poisoned");
        assertEquals("OUTBOX_EVENT_NOT_POISONED", again.text("code"));
    }

    @Test
    @DisplayName("a consumer cannot see or requeue outbox rows; nobody can delete one")
    void consumersRefused() {
        UUID id = poisonedRow("tenant-poison-" + UUID.randomUUID());
        String consumer = TestTokens.consumer("tenant-poison-consumer");
        assertEquals(403, get("/api/v1/admin/outbox/poison", consumer).status());
        assertEquals(403, post("/api/v1/admin/outbox/" + id + "/requeue", consumer, Map.of(), "").status());
        assertEquals(5, evidenceJdbc.queryForObject(
                "SELECT publish_attempts FROM outbox_event WHERE id = ?", Integer.class, id));
    }
}

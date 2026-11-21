// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.sensitivity;

import com.explore.aigateway.api.support.AbstractApiIT;
import com.explore.aigateway.api.support.SseClient;
import com.explore.aigateway.api.support.SseClient.Event;
import com.explore.aigateway.api.support.TestTokens;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 13.2: the level the gateway gives a request, where the request goes because of it, and what is recorded about
 * it (the level, in the ledger row, the event and one metric label, and never the detected value).
 */
@DisplayName("Sensitivity routing: the level decides the model, and only the level is recorded (13.2)")
class SensitivityRoutingIT extends AbstractApiIT {

    @Autowired
    MeterRegistry meters;

    private static String freshTenant() {
        return "tenant-sens-" + UUID.randomUUID().toString().substring(0, 8);
    }

    private static String key() {
        return "sens-" + UUID.randomUUID();
    }

    private Map<String, Object> onlyRow(String tenant) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        List<Map<String, Object>> rows = List.of();
        while (rows.isEmpty() && System.nanoTime() < deadline) {
            rows = evidenceJdbc.queryForList("""
                    SELECT id, status, model_key, data_sensitivity, routing_reason
                      FROM invocation_ledger WHERE tenant_id = ?""", tenant);
            if (rows.isEmpty()) {
                try {
                    Thread.sleep(50);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        assertEquals(1, rows.size(), "one row");
        return rows.get(0);
    }

    private Map<String, Object> call(String content) {
        String tenant = freshTenant();
        Reply reply = chat(TestTokens.consumer(tenant), key(), chatBody(content));
        assertEquals(200, reply.status(), String.valueOf(reply.body()));
        return onlyRow(tenant);
    }

    @Test
    @DisplayName("no identifier: PUBLIC, and the first configured model keeps serving it")
    void plainIsPublic() {
        Map<String, Object> row = call("what is the settlement cycle for domestic transfers");
        assertEquals("PUBLIC", row.get("data_sensitivity"));
        assertEquals("stub-echo", row.get("model_key"));
    }

    @Test
    @DisplayName("an email address: INTERNAL, still served by the first configured model")
    void emailIsInternal() {
        Map<String, Object> row = call("draft a reply to jane.doe@example.com about the invoice");
        assertEquals("INTERNAL", row.get("data_sensitivity"));
        assertEquals("stub-echo", row.get("model_key"));
    }

    @Test
    @DisplayName("a card number: RESTRICTED, routed past the public models to the private one, with the reason recorded")
    void cardIsRestricted() {
        Map<String, Object> row = call("refund card 4111 1111 1111 1111 for the customer");
        assertEquals("RESTRICTED", row.get("data_sensitivity"));
        assertEquals("stub-private", row.get("model_key"));
        String reason = String.valueOf(row.get("routing_reason"));
        assertTrue(reason.contains("not cleared for RESTRICTED"), reason);
        assertFalse(reason.contains("4111"), "the reason names models and levels, never the value");
    }

    @Test
    @DisplayName("the highest level found wins: an email and a card together are RESTRICTED")
    void highestWins() {
        Map<String, Object> row = call("refund card 4111 1111 1111 1111 and email jane.doe@example.com");
        assertEquals("RESTRICTED", row.get("data_sensitivity"));
        assertEquals("stub-private", row.get("model_key"));
    }

    @Test
    @DisplayName("a tenant minimum of RESTRICTED applies to a prompt with nothing sensitive in it")
    void tenantMinimumRaisesTheLevel() {
        Reply reply = chat(TestTokens.consumer("tenant-sens-vault"), key(), chatBody("what is the settlement cycle"));
        assertEquals(200, reply.status(), String.valueOf(reply.body()));
        Map<String, Object> row = evidenceJdbc.queryForList("""
                SELECT model_key, data_sensitivity FROM invocation_ledger WHERE tenant_id = 'tenant-sens-vault'
                ORDER BY created_at DESC LIMIT 1""").get(0);
        assertEquals("RESTRICTED", row.get("data_sensitivity"));
        assertEquals("stub-private", row.get("model_key"));
    }

    @Test
    @DisplayName("a stream is routed the same way: the routed event names the private model")
    void streamIsRoutedToo() throws Exception {
        String tenant = freshTenant();
        try (SseClient client = SseClient.open(port, "/api/v1/chat/stream", TestTokens.consumer(tenant), key(),
                objectMapper.writeValueAsString(chatBody("refund card 4111 1111 1111 1111")))) {
            List<Event> events = client.readAll();
            assertEquals("routed", events.get(0).name());
            assertEquals("stub-private", objectMapper.readTree(events.get(0).data()).get("model").asText());
            assertEquals("completed", events.get(events.size() - 1).name());
        }
        assertEquals("RESTRICTED", onlyRow(tenant).get("data_sensitivity"));
    }

    @Test
    @DisplayName("the event carries the level as an enum name and the row carries no detected value")
    void eventAndRowCarryOnlyTheLevel() {
        Map<String, Object> row = call("refund card 4111 1111 1111 1111 for the customer");
        String payload = evidenceJdbc.queryForObject(
                "SELECT payload::text FROM outbox_event WHERE aggregate_id = ?", String.class, row.get("id"));
        assertNotNull(payload);
        assertTrue(payload.contains("\"dataSensitivity\": \"RESTRICTED\""), payload);
        assertFalse(payload.contains("4111"));
        String wholeRow = evidenceJdbc.queryForObject(
                "SELECT row_to_json(t)::text FROM invocation_ledger t WHERE id = ?", String.class, row.get("id"));
        assertFalse(wholeRow.contains("4111"));
    }

    @Test
    @DisplayName("the invocation counter has a sensitivity label with at most the three levels and none")
    void metricLabelIsBounded() {
        call("refund card 4111 1111 1111 1111 for the customer");
        Set<String> seen = new HashSet<>();
        for (Counter counter : meters.find("gateway.invocations").counters()) {
            String level = counter.getId().getTag("sensitivity");
            assertNotNull(level, "every invocation series has the label");
            seen.add(level);
        }
        assertTrue(seen.contains("RESTRICTED"), seen.toString());
        assertTrue(Set.of("PUBLIC", "INTERNAL", "RESTRICTED", "none").containsAll(seen), seen.toString());
    }

    @Test
    @DisplayName("a row written before classification (an idempotent replay) has no level")
    void replayRowHasNoLevel() {
        String tenant = freshTenant();
        String sameKey = key();
        assertEquals(200, chat(TestTokens.consumer(tenant), sameKey, chatBody("hello there")).status());
        assertEquals(200, chat(TestTokens.consumer(tenant), sameKey, chatBody("hello there")).status());
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        List<Map<String, Object>> rows = List.of();
        while (rows.size() < 2 && System.nanoTime() < deadline) {
            rows = evidenceJdbc.queryForList(
                    "SELECT status, data_sensitivity FROM invocation_ledger WHERE tenant_id = ? ORDER BY created_at",
                    tenant);
        }
        assertEquals(2, rows.size());
        assertEquals("IDEMPOTENT_REPLAY", rows.get(1).get("status"));
        assertNull(rows.get(1).get("data_sensitivity"));
    }
}

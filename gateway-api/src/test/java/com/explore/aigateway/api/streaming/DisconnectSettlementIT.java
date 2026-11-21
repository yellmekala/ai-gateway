// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.streaming;

import com.explore.aigateway.api.support.SseClient;
import com.explore.aigateway.api.support.SseClient.Event;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * RELEASE-BLOCKING (plan 7.3). A client that disconnects mid-stream does not un-spend what the provider produced:
 * exactly one ledger row, PARTIAL_STREAM, settled from the usage the provider reported, reservation settled (not
 * released), the key held. Over a real socket: the client closes its connection the way a browser tab does.
 */
@DisplayName("Disconnect mid-stream: settlement from reported usage (plan 7.3, blocking)")
class DisconnectSettlementIT extends AbstractStreamingIT {

    /** Reads {@code tokens} token events, then closes the connection. */
    private void readThenLeave(SseClient client, int tokens) {
        int seen = 0;
        for (Event e = client.next(); e != null && seen < tokens; e = client.next()) {
            if (e.name().equals("token")) {
                seen++;
            }
        }
        client.close();
    }

    @Test
    @DisplayName("one PARTIAL_STREAM row, usage as the provider reported it, reservation settled, key held")
    void disconnectIsSettledFromReportedUsage() {
        String tenant = freshTenant();
        String key = key();
        SseClient client = stream(tenant, key, "[[stub:chunks=500]] [[stub:chunkdelay=20]] [[stub:usage=early]] go");
        assertEquals(200, client.status());
        readThenLeave(client, 3);

        List<Map<String, Object>> rows = awaitLedger(tenant, 1);
        assertEquals(1, rows.size(), "exactly one row for the stream, however it ended");
        Map<String, Object> row = rows.get(0);
        assertEquals("PARTIAL_STREAM", row.get("status"));
        assertEquals("EXECUTED", row.get("execution_certainty"), "the provider ran it; a cut is not a refund");
        assertEquals("PROVIDER_REPORTED", row.get("usage_source"));
        assertEquals(500, row.get("output_tokens"), "the provider's own count, not a guess");
        assertNotNull(row.get("actual_cost_usd"));
        assertTrue(((String) row.get("routing_reason")).startsWith("stream client_disconnected after "),
                (String) row.get("routing_reason"));

        Map<String, Object> reservation = awaitReservation(tenant);
        assertEquals("SETTLED", reservation.get("state"), "settled at what was produced, never released");
        assertEquals(((Number) row.get("input_tokens")).longValue() + 500, ((Number) reservation.get("actual_tokens")).longValue());
        assertEquals("UNKNOWN_OUTCOME", idempotencyState(tenant, key), "a retry must be a deliberate new key");
        assertEquals(0, evidenceJdbc.queryForObject("SELECT count(*) FROM budget_reservation WHERE tenant_id = ? "
                + "AND state = 'RESERVED'", Integer.class, tenant), "no reservation is left open");
    }

    @Test
    @DisplayName("repeated disconnects at different points each leave exactly one row and no open reservation")
    void everyDisconnectLeavesOneRow() {
        String tenant = freshTenant();
        int streams = 6;
        for (int i = 0; i < streams; i++) {
            SseClient client = stream(tenant, key(),
                    "[[stub:chunks=300]] [[stub:chunkdelay=10]] [[stub:usage=early]] go " + i);
            readThenLeave(client, 1 + i);
        }
        List<Map<String, Object>> rows = awaitLedger(tenant, streams);
        sleep(500);
        rows = ledger(tenant);
        assertEquals(streams, rows.size(), "one row per stream, no duplicates from racing ends");
        assertTrue(rows.stream().allMatch(r -> "PARTIAL_STREAM".equals(r.get("status"))), rows.toString());
        long open = evidenceJdbc.queryForObject("SELECT count(*) FROM budget_reservation WHERE tenant_id = ? "
                + "AND state = 'RESERVED'", Long.class, tenant);
        assertEquals(0, open);
        long fromRows = rows.stream().mapToLong(r -> ((Number) r.get("input_tokens")).longValue()
                + ((Number) r.get("output_tokens")).longValue()).sum();
        BigDecimal settled = evidenceJdbc.queryForObject("SELECT settled_tokens FROM budget_window_usage "
                + "WHERE tenant_id = ?", BigDecimal.class, tenant);
        assertEquals(fromRows, settled.longValue(), "the budget counts exactly what the ledger rows say was produced");
        assertEquals(streams * 305L, fromRows, "6 streams of 300 reported output tokens and 5 input tokens each");
    }

    @Test
    @DisplayName("a disconnect before the first chunk is UNKNOWN_OUTCOME: no tokens, no actual cost, reservation held")
    void disconnectBeforeTheFirstChunkIsHeld() {
        String tenant = freshTenant();
        String key = key();
        SseClient client = stream(tenant, key, "[[stub:chunks=3]] [[stub:chunkdelay=1500]] go");
        assertEquals("routed", client.next().name());
        client.close(); // gone before the provider has produced anything

        List<Map<String, Object>> rows = awaitLedger(tenant, 1);
        Map<String, Object> row = rows.get(0);
        assertEquals("UNKNOWN_OUTCOME", row.get("status"));
        assertEquals("UNKNOWN", row.get("execution_certainty"));
        assertNull(row.get("actual_cost_usd"), "unknown is not zero");
        assertNull(row.get("output_tokens"));
        assertEquals("UNKNOWN_OUTCOME", awaitReservation(tenant).get("state"), "held for the reconciler, not guessed");
        assertEquals("UNKNOWN_OUTCOME", idempotencyState(tenant, key));
    }

    @Test
    @DisplayName("a stream that finished before the client closed is OK, not partial")
    void completedBeforeCloseIsOk() {
        String tenant = freshTenant();
        SseClient client = stream(tenant, key(), "[[stub:chunks=4]] go");
        List<Event> events = client.readAll();
        client.close();
        assertEquals("completed", events.get(events.size() - 1).name());
        assertEquals("OK", awaitLedger(tenant, 1).get(0).get("status"));
    }
}

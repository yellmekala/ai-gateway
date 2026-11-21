// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.streaming;

import com.explore.aigateway.api.support.SseClient;
import com.explore.aigateway.api.support.SseClient.Event;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 7.4: when the provider reports no usage, the number on the row is an estimate and the row says so, for
 * good. The estimate is of what was actually received, so it also shows the provider was stopped soon after the
 * client left rather than being left to run to its ceiling.
 */
@DisplayName("No usage reported: ESTIMATED is the label that stays (plan 7.4)")
class EstimatedUsageIT extends AbstractStreamingIT {

    @Test
    @DisplayName("a cut stream with no reported usage is settled at an estimate of what arrived, labelled ESTIMATED")
    void partialStreamWithoutUsageIsEstimated() {
        String tenant = freshTenant();
        SseClient client = stream(tenant, key(), "[[stub:chunks=2000]] [[stub:chunkdelay=15]] [[stub:usage=none]] go");
        int seen = 0;
        for (Event e = client.next(); e != null && seen < 4; e = client.next()) {
            if (e.name().equals("token")) {
                seen++;
            }
        }
        client.close();

        Map<String, Object> row = awaitLedger(tenant, 1).get(0);
        assertEquals("PARTIAL_STREAM", row.get("status"));
        assertEquals("ESTIMATED", row.get("usage_source"));
        int output = ((Number) row.get("output_tokens")).intValue();
        assertTrue(output >= 4, "at least what the client saw: " + output);
        assertTrue(output < 200, "and not the ceiling: the provider was stopped soon after the client left (" + output
                + " of 2000)");
        assertNotNull(row.get("actual_cost_usd"), "an estimate is priced; null would mean unknown");
        assertEquals("SETTLED", awaitReservation(tenant).get("state"));
    }

    @Test
    @DisplayName("a stream that completes with no reported usage is OK and still ESTIMATED")
    void completedWithoutUsageIsEstimated() {
        String tenant = freshTenant();
        try (SseClient client = stream(tenant, key(), "[[stub:chunks=7]] [[stub:usage=none]] go")) {
            List<Event> events = client.readAll();
            Event last = events.get(events.size() - 1);
            assertEquals("completed", last.name());
            assertEquals("ESTIMATED", json(last.data()).get("usage").get("source").asText(),
                    "the client is told the number is an estimate too");
        }
        Map<String, Object> row = awaitLedger(tenant, 1).get(0);
        assertEquals("OK", row.get("status"));
        assertEquals("ESTIMATED", row.get("usage_source"));
        assertTrue(((Number) row.get("output_tokens")).intValue() > 0);
    }

    @Test
    @DisplayName("the label is not upgraded later: the row stays ESTIMATED however long it is left")
    void labelStays() {
        String tenant = freshTenant();
        try (SseClient client = stream(tenant, key(), "[[stub:chunks=3]] [[stub:usage=none]] go")) {
            client.readAll();
        }
        awaitLedger(tenant, 1);
        sleep(1500);
        assertEquals("ESTIMATED", ledger(tenant).get(0).get("usage_source"));
    }
}

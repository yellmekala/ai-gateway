// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.streaming;

import com.explore.aigateway.api.resilience.ModelGuards;
import com.explore.aigateway.api.support.SseClient;
import com.explore.aigateway.api.support.SseClient.Event;
import com.explore.aigateway.api.support.TestTokens;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * D1.1.5: the data-sensitivity level and the time to first token that the ledger stores are also returned to the
 * caller. Every value asserted here is compared with the ledger row of the same call, not with a constant.
 */
@DisplayName("Response fields: dataSensitivity and firstTokenMs match the ledger row (D1.1.5)")
class ResponseFieldsIT extends AbstractStreamingIT {

    private static final String CARD_PROMPT = "Summarise the dispute on card 4111 1111 1111 1111 for the customer";

    @Autowired
    ModelGuards guards;

    @AfterEach
    void closeCircuits() {
        for (String model : List.of("stub-echo", "stub-echo-b", "stub-private")) {
            guards.breaker(model).transitionToClosedState();
        }
    }

    private Map<String, Object> row(String tenant, String invocationId) {
        return evidenceJdbc.queryForMap(
                "SELECT status, data_sensitivity, first_token_ms FROM invocation_ledger WHERE tenant_id = ? AND id = ?::uuid",
                tenant, invocationId);
    }

    @Test
    @DisplayName("POST /chat returns dataSensitivity equal to the row's; firstTokenMs is absent and the row's is null")
    void chatReturnsSensitivityAndNoFirstToken() {
        String tenant = freshTenant();
        for (String prompt : List.of("hello", CARD_PROMPT)) {
            Reply reply = chat(TestTokens.consumer(tenant), key(), chatBody(prompt));
            assertEquals(200, reply.status(), String.valueOf(reply.body()));
            awaitLedger(tenant, 1);
            Map<String, Object> row = row(tenant, reply.text("invocationId"));
            assertNotNull(reply.text("dataSensitivity"));
            assertEquals(row.get("data_sensitivity"), reply.text("dataSensitivity"));
            assertFalse(reply.body().has("firstTokenMs"), "non-stream calls have no first-token time");
            assertNull(row.get("first_token_ms"));
            if (prompt == CARD_PROMPT) {
                assertEquals("RESTRICTED", reply.text("dataSensitivity"));
            }
        }
    }

    @Test
    @DisplayName("a same-key replay carries no level (its own row is not classified), matching its row")
    void replayCarriesNoLevel() {
        String tenant = freshTenant();
        String key = key();
        Reply first = chat(TestTokens.consumer(tenant), key, chatBody("hello"));
        Reply replay = chat(TestTokens.consumer(tenant), key, chatBody("hello"));
        assertEquals("IDEMPOTENT_REPLAY", replay.text("status"));
        assertFalse(replay.body().has("dataSensitivity"));
        assertNull(row(tenant, replay.text("invocationId")).get("data_sensitivity"));
        assertNotNull(first.text("dataSensitivity"));
    }

    @Test
    @DisplayName("the stream's completed event returns dataSensitivity and firstTokenMs equal to the row's")
    void streamCompletedEventMatchesRow() {
        String tenant = freshTenant();
        JsonNode completed;
        try (SseClient client = stream(tenant, key(), "[[stub:chunks=2]] [[stub:chunkdelay=100]] go")) {
            List<Event> events = client.readAll();
            Event last = events.get(events.size() - 1);
            assertEquals("completed", last.name());
            completed = json(last.data());
        }
        awaitLedger(tenant, 1);
        Map<String, Object> row = row(tenant, completed.get("invocationId").asText());
        assertNotNull(row.get("first_token_ms"), "the stream produced a token");
        assertEquals(((Number) row.get("first_token_ms")).intValue(), completed.get("firstTokenMs").asInt());
        assertTrue(completed.get("firstTokenMs").asInt() >= 100);
        assertEquals(row.get("data_sensitivity"), completed.get("dataSensitivity").asText());
    }

    @Test
    @DisplayName("a stream that produced no token omits firstTokenMs, as the row's is null")
    void streamWithoutTokenOmitsFirstToken() {
        String tenant = freshTenant();
        JsonNode last;
        try (SseClient client = stream(tenant, key(), "[[stub:chunks=3]] [[stub:cutafter=0]] go")) {
            List<Event> events = client.readAll();
            last = json(events.get(events.size() - 1).data());
        }
        awaitLedger(tenant, 1);
        Map<String, Object> row = row(tenant, last.get("invocationId").asText());
        assertNull(row.get("first_token_ms"));
        assertFalse(last.has("firstTokenMs"));
        assertEquals(row.get("data_sensitivity"), last.get("dataSensitivity").asText());
    }

    @Test
    @DisplayName("SENSITIVITY_BLOCKED names the level in details, equal to the row's, and never the matched value")
    void blockedErrorCarriesLevel() {
        String tenant = freshTenant();
        guards.breaker("stub-private").transitionToForcedOpenState();
        Reply refused = chat(TestTokens.consumer(tenant), key(), chatBody(CARD_PROMPT));
        assertEquals(422, refused.status(), String.valueOf(refused.body()));
        assertEquals("SENSITIVITY_BLOCKED", refused.text("code"));
        awaitLedger(tenant, 1);
        Map<String, Object> row = row(tenant, refused.text("invocationId"));
        assertEquals("RESTRICTED", row.get("data_sensitivity"));
        assertEquals(row.get("data_sensitivity"), refused.body().get("details").get("dataSensitivity").asText());
        assertFalse(String.valueOf(refused.body()).contains("4111"));
    }
}

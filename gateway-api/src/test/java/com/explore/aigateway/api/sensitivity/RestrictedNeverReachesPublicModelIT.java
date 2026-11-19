// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.sensitivity;

import com.explore.aigateway.api.resilience.ModelGuards;
import com.explore.aigateway.api.support.AbstractApiIT;
import com.explore.aigateway.api.support.SseClient;
import com.explore.aigateway.api.support.TestTokens;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * RELEASE-BLOCKING (plan 13.2, ADR-20). Data the detectors classed RESTRICTED is never sent to a model that is not
 * cleared for it, whatever else is going on: not as a first choice, not on failover, not because the cleared model is
 * down, not on a stream.
 * <p>
 * Method. The "public" models are stub-echo and stub-echo-b (cleared to INTERNAL); the private one is stub-private
 * (RESTRICTED). The request carries a synthetic test card number, which the pattern detector classes RESTRICTED. The
 * private model's circuit is forced open, which is the situation that tempts a failover. Then two independent pieces of
 * evidence are read: the ledger (no row names a public model for this tenant) and the circuit breakers' own call
 * counters (no call reached either public model's guard, before or after). The control cases prove the counters count.
 */
@DisplayName("RESTRICTED data never reaches a public model (13.2, release-blocking)")
class RestrictedNeverReachesPublicModelIT extends AbstractApiIT {

    private static final String CARD_PROMPT = "Summarise the dispute on card 4111 1111 1111 1111 for the customer";
    private static final List<String> PUBLIC_MODELS = List.of("stub-echo", "stub-echo-b");

    @Autowired
    ModelGuards guards;

    @Autowired
    MeterRegistry meters;

    @AfterEach
    void closeCircuits() {
        for (String model : List.of("stub-echo", "stub-echo-b", "stub-private")) {
            guards.breaker(model).transitionToClosedState();
        }
    }

    private static String freshTenant() {
        return "tenant-rest-" + UUID.randomUUID().toString().substring(0, 8);
    }

    private static String key() {
        return "rest-" + UUID.randomUUID();
    }

    /** Every call that reached this model's guard, of any outcome: a cumulative count, not a window. */
    private long guardedCalls(String model) {
        long total = 0;
        for (Meter m : meters.find("resilience4j.circuitbreaker.calls").tag("name", model).meters()) {
            if (m instanceof Timer timer) {
                total += timer.count();
            }
        }
        return total;
    }

    private long publicCalls() {
        return PUBLIC_MODELS.stream().mapToLong(this::guardedCalls).sum();
    }

    private List<Map<String, Object>> rows(String tenant) {
        return evidenceJdbc.queryForList("""
                SELECT status, model_key, data_sensitivity, execution_certainty, reservation_id
                  FROM invocation_ledger WHERE tenant_id = ? ORDER BY created_at""", tenant);
    }

    private List<Map<String, Object>> awaitRows(String tenant, int count) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        List<Map<String, Object>> found = rows(tenant);
        while (found.size() < count && System.nanoTime() < deadline) {
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            found = rows(tenant);
        }
        return found;
    }

    private void assertNoPublicModelOnTheLedger(String tenant) {
        for (Map<String, Object> row : rows(tenant)) {
            assertFalse(PUBLIC_MODELS.contains(row.get("model_key")),
                    "a RESTRICTED call was recorded against a public model: " + row);
        }
    }

    @Test
    @DisplayName("control: with the private model up, a card prompt is served by it and no public model is called")
    void servedByThePrivateModel() {
        String tenant = freshTenant();
        long publicBefore = publicCalls();
        long privateBefore = guardedCalls("stub-private");

        Reply reply = chat(TestTokens.consumer(tenant), key(), chatBody(CARD_PROMPT));

        assertEquals(200, reply.status(), String.valueOf(reply.body()));
        assertEquals("OK", reply.text("status"));
        List<Map<String, Object>> rows = awaitRows(tenant, 1);
        assertEquals("stub-private", rows.get(0).get("model_key"));
        assertEquals("RESTRICTED", rows.get(0).get("data_sensitivity"));
        assertEquals(privateBefore + 1, guardedCalls("stub-private"), "the counter does count a send");
        assertEquals(publicBefore, publicCalls(), "no public model was called");
    }

    @Test
    @DisplayName("the private model's circuit is open: refused with SENSITIVITY_BLOCKED, one row, nothing sent to a public model")
    void privateModelDownIsARefusalNotAFailover() {
        String tenant = freshTenant();
        guards.breaker("stub-private").transitionToForcedOpenState();
        long publicBefore = publicCalls();
        String repeatedKey = key();

        Reply refused = chat(TestTokens.consumer(tenant), repeatedKey, chatBody(CARD_PROMPT));

        assertEquals(422, refused.status(), String.valueOf(refused.body()));
        assertEquals("SENSITIVITY_BLOCKED", refused.text("code"));
        assertFalse(String.valueOf(refused.body()).contains("4111"), "the refusal does not echo the request");

        List<Map<String, Object>> rows = awaitRows(tenant, 1);
        assertEquals(1, rows.size(), "exactly one ledger row");
        assertEquals("SENSITIVITY_BLOCKED", rows.get(0).get("status"));
        assertEquals("RESTRICTED", rows.get(0).get("data_sensitivity"));
        assertEquals("NOT_EXECUTED", rows.get(0).get("execution_certainty"));
        assertNoPublicModelOnTheLedger(tenant);
        assertEquals(publicBefore, publicCalls(), "zero calls reached a public model's guard");
        assertEquals("RELEASED", evidenceJdbc.queryForObject(
                "SELECT state FROM budget_reservation WHERE tenant_id = ?", String.class, tenant),
                "the reservation was released, not held");

        // The key was released, so the same request once the model is back is processed, not replayed as a refusal.
        guards.breaker("stub-private").transitionToClosedState();
        Reply retried = chat(TestTokens.consumer(tenant), repeatedKey, chatBody(CARD_PROMPT));
        assertEquals(200, retried.status(), String.valueOf(retried.body()));
        assertEquals("OK", retried.text("status"));
        assertEquals("stub-private", awaitRows(tenant, 2).get(1).get("model_key"));
        assertEquals(publicBefore, publicCalls(), "still nothing sent to a public model");
    }

    @Test
    @DisplayName("every circuit open: still refused, never routed to a model that is not cleared")
    void everyCircuitOpen() {
        String tenant = freshTenant();
        for (String model : List.of("stub-echo", "stub-echo-b", "stub-private")) {
            guards.breaker(model).transitionToForcedOpenState();
        }
        long publicBefore = publicCalls();

        Reply refused = chat(TestTokens.consumer(tenant), key(), chatBody(CARD_PROMPT));

        assertEquals(422, refused.status());
        assertEquals("SENSITIVITY_BLOCKED", refused.text("code"));
        assertNoPublicModelOnTheLedger(tenant);
        assertEquals(publicBefore, publicCalls());
    }

    @Test
    @DisplayName("a tenant whose minimum is RESTRICTED gets the same protection for a prompt with no identifier in it")
    void tenantMinimumIsEnforcedTheSameWay() {
        guards.breaker("stub-private").transitionToForcedOpenState();
        String tenant = "tenant-sens-vault";
        long publicBefore = publicCalls();

        Reply refused = chat(TestTokens.consumer(tenant), key(), chatBody("what is the settlement cycle"));

        assertEquals("SENSITIVITY_BLOCKED", refused.text("code"));
        assertEquals(publicBefore, publicCalls());
        assertTrue(rows(tenant).stream().noneMatch(r -> PUBLIC_MODELS.contains(r.get("model_key"))));
    }

    @Test
    @DisplayName("a stream is held to the same rule: with the private model down nothing is sent to a public one")
    void streamsAreHeldToIt() {
        String tenant = freshTenant();
        guards.breaker("stub-private").transitionToForcedOpenState();
        long publicBefore = publicCalls();

        try (SseClient client = stream(tenant, key(), CARD_PROMPT)) {
            client.readAll();
        }

        List<Map<String, Object>> rows = awaitRows(tenant, 1);
        assertEquals(1, rows.size());
        assertNotEquals("OK", rows.get(0).get("status"), "nothing answered it");
        assertNoPublicModelOnTheLedger(tenant);
        assertEquals(publicBefore, publicCalls(), "zero calls reached a public model's guard");
    }

    @Test
    @DisplayName("the filter does not break ordinary failover: a PUBLIC call still fails over between public models")
    void publicFailoverStillWorks() {
        String tenant = freshTenant();
        guards.breaker("stub-echo").transitionToForcedOpenState();

        Reply reply = chat(TestTokens.consumer(tenant), key(), chatBody("route around the open circuit"));

        assertEquals("FALLBACK_OK", reply.text("status"));
        List<Map<String, Object>> rows = awaitRows(tenant, 1);
        assertEquals("stub-echo-b", rows.get(0).get("model_key"));
        assertEquals("PUBLIC", rows.get(0).get("data_sensitivity"));
    }

    private SseClient stream(String tenant, String key, String content) {
        try {
            return SseClient.open(port, "/api/v1/chat/stream", TestTokens.consumer(tenant), key,
                    objectMapper.writeValueAsString(chatBody(content)));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}

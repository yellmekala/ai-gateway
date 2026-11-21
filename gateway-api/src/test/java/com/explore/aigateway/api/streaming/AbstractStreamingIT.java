// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.streaming;

import com.explore.aigateway.api.support.AbstractApiIT;
import com.explore.aigateway.api.support.SseClient;
import com.explore.aigateway.api.support.TestTokens;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Helpers for the streaming tests: a fresh tenant per test, a stream client, and ledger and budget evidence. */
abstract class AbstractStreamingIT extends AbstractApiIT {

    protected static String freshTenant() {
        return "tenant-stream-" + UUID.randomUUID().toString().substring(0, 8);
    }

    protected static String key() {
        return "stream-" + UUID.randomUUID();
    }

    protected SseClient stream(String tenant, String key, String content) {
        try {
            return SseClient.open(port, "/api/v1/chat/stream", TestTokens.consumer(tenant), key,
                    objectMapper.writeValueAsString(chatBody(content)));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    protected JsonNode json(String text) {
        try {
            return objectMapper.readTree(text);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    protected List<Map<String, Object>> ledger(String tenant) {
        return evidenceJdbc.queryForList("""
                SELECT id, status, usage_source, input_tokens, output_tokens, actual_cost_usd, estimated_cost_usd,
                       routing_reason, reservation_id, execution_certainty, model_key
                FROM invocation_ledger WHERE tenant_id = ? ORDER BY created_at""", tenant);
    }

    /** Waits for the ledger to hold {@code rows} rows for the tenant: the row is written after the client has gone. */
    protected List<Map<String, Object>> awaitLedger(String tenant, int rows) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        List<Map<String, Object>> found = ledger(tenant);
        while (found.size() < rows && System.nanoTime() < deadline) {
            sleep(50);
            found = ledger(tenant);
        }
        return found;
    }

    protected Map<String, Object> reservationOf(String tenant) {
        return evidenceJdbc.queryForMap("SELECT state, actual_tokens, actual_cost_usd FROM budget_reservation "
                + "WHERE tenant_id = ? ORDER BY reserved_at DESC LIMIT 1", tenant);
    }

    /** Waits until the reservation has left RESERVED: it is settled in the same transaction as the ledger row. */
    protected Map<String, Object> awaitReservation(String tenant) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        Map<String, Object> reservation = reservationOf(tenant);
        while ("RESERVED".equals(reservation.get("state")) && System.nanoTime() < deadline) {
            sleep(50);
            reservation = reservationOf(tenant);
        }
        return reservation;
    }

    protected String idempotencyState(String tenant, String key) {
        return evidenceJdbc.queryForObject("SELECT state FROM idempotency_record WHERE tenant_id = ? "
                + "AND idempotency_key = ?", String.class, tenant, key);
    }

    protected static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}

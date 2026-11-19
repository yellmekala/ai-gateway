// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.chat;

import com.explore.aigateway.api.support.AbstractApiIT;
import com.explore.aigateway.api.support.TestTokens;
import com.explore.aigateway.core.ledger.LedgerEntry;
import com.explore.aigateway.core.ledger.LedgerStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("POST /api/v1/chat behind JWT + RBAC (plan 1.4)")
class ChatEndpointIT extends AbstractApiIT {

    @Autowired
    LedgerStore ledgerStore;

    private static String key() {
        return "key-" + UUID.randomUUID();
    }

    @Test
    @DisplayName("a governed call returns OK and writes one ledger row with no payload")
    void governedCall() {
        Reply reply = chat(TestTokens.consumer("tenant-chat"), key(), chatBody("summarise the reconciliation run"));

        assertEquals(200, reply.status());
        assertEquals("OK", reply.text("status"));
        assertNotNull(reply.text("output"));
        assertTrue(reply.headers().containsKey("x-correlation-id"));

        UUID invocationId = UUID.fromString(reply.text("invocationId"));
        LedgerEntry row = ledgerStore.findById("tenant-chat", invocationId).orElseThrow();
        assertEquals("STUB", row.provider());
        assertEquals("p1", row.policyVersion());
        assertEquals(4, row.inputTokens());
        assertFalse(row.toString().contains("reconciliation"), "ledger row must not carry prompt text");
    }

    @Test
    @DisplayName("no token is 401, in the standard error shape")
    void missingToken() {
        Reply reply = chat(null, key(), chatBody("hi"));
        assertEquals(401, reply.status());
        assertEquals("UNAUTHENTICATED", reply.text("code"));
    }

    @Test
    @DisplayName("a token without the consumer role is 403")
    void wrongRole() {
        Reply reply = chat(TestTokens.token("tenant-chat", "ops", List.of("GATEWAY_OPERATOR")), key(), chatBody("hi"));
        assertEquals(403, reply.status());
        assertEquals("FORBIDDEN", reply.text("code"));
    }

    @Test
    @DisplayName("wrong issuer, wrong audience, expired, forged signature and missing tenant are all 401")
    void tokenValidation() {
        List<String> bad = List.of(
                TestTokens.builder().issuer("https://evil.example").sign(),
                TestTokens.builder().audience("some-other-service").sign(),
                TestTokens.builder().expiresAt(Instant.now().minusSeconds(120)).sign(),
                TestTokens.builder().forged().sign(),
                TestTokens.builder().tenant(null).sign());
        for (String token : bad) {
            assertEquals(401, chat(token, key(), chatBody("hi")).status());
        }
    }

    @Test
    @DisplayName("the gateway does not cap token lifetime: exp is required and enforced, the issuer picks the value (PLATFORM_FACTS 2)")
    void tokenLifetimeIsTheIssuersChoice() {
        String yearLong = TestTokens.builder().tenant("tenant-chat").roles(List.of("GATEWAY_CONSUMER"))
                .expiresAt(Instant.now().plusSeconds(365L * 24 * 3600)).sign();
        assertEquals(200, chat(yearLong, key(), chatBody("hi")).status());
    }

    @Test
    @DisplayName("a tenant header is refused even with a valid token")
    void tenantHeaderRejected() {
        Reply reply = post("/api/v1/chat", TestTokens.consumer("tenant-chat"),
                Map.of("Idempotency-Key", key(), "X-Tenant-Id", "tenant-other"), chatBody("hi"));
        assertEquals(400, reply.status());
        assertEquals("TENANT_OVERRIDE_REJECTED", reply.text("code"));
    }

    @Test
    @DisplayName("a tenantId field in the body is refused, not ignored")
    void tenantBodyFieldRejected() {
        Map<String, Object> body = new java.util.HashMap<>(chatBody("hi"));
        body.put("tenantId", "tenant-other");
        Reply reply = chat(TestTokens.consumer("tenant-chat"), key(), body);
        assertEquals(400, reply.status());
        assertEquals("INVALID_REQUEST", reply.text("code"));
    }

    @Test
    @DisplayName("the Idempotency-Key header is mandatory")
    void idempotencyKeyRequired() {
        Reply reply = post("/api/v1/chat", TestTokens.consumer("tenant-chat"), Map.of(), chatBody("hi"));
        assertEquals(400, reply.status());
        assertEquals("MISSING_HEADER", reply.text("code"));
    }

    @Test
    @DisplayName("an Idempotency-Key outside 8..128 characters is a 400, not a 500 (found by the Phase 10 demo)")
    void idempotencyKeyLengthIsAClientError() {
        Reply reply = chat(TestTokens.consumer("tenant-chat"), "short-1", chatBody("hi"));
        assertEquals(400, reply.status());
        assertEquals("INVALID_REQUEST", reply.text("code"));
        assertFalse(reply.body().toString().contains("short-1"), "the rejected value is not echoed");
    }

    @Test
    @DisplayName("stub failure still writes a ledger row and returns a typed error")
    void failurePathWritesLedger() {
        Reply reply = chat(TestTokens.consumer("tenant-chat"), key(), chatBody("[[stub:fail=UNKNOWN]] go"));

        assertEquals(504, reply.status());
        assertEquals("UNKNOWN_OUTCOME", reply.text("code"));
        UUID invocationId = UUID.fromString(reply.text("invocationId"));
        LedgerEntry row = ledgerStore.findById("tenant-chat", invocationId).orElseThrow();
        assertEquals("UNKNOWN_OUTCOME", row.status().name());
        assertEquals("UNKNOWN", row.executionCertainty().name());
    }
}

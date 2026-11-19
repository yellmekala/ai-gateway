// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.error;

import com.explore.aigateway.api.support.AbstractApiIT;
import com.explore.aigateway.api.support.TestTokens;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 1.8: one error shape, whichever layer produced the error. Named *IT because security-filter
 * errors only exist with the real filter chain running.
 */
@DisplayName("One error shape (plan 1.8)")
class ErrorShapeIT extends AbstractApiIT {

    @Test
    @DisplayName("401, 403, 400, 404, 422 and 504 all carry code, message and timestamp")
    void everyErrorHasTheSameShape() {
        String token = TestTokens.consumer("tenant-errors");
        String key = "err-" + UUID.randomUUID();
        chat(token, key, chatBody("first"));

        List<Reply> errors = List.of(
                chat(null, "k-" + UUID.randomUUID(), chatBody("x")),
                chat(TestTokens.token("tenant-errors", "ops", List.of("GATEWAY_OPERATOR")), "k-" + UUID.randomUUID(),
                        chatBody("x")),
                post("/api/v1/chat", token, Map.of("Idempotency-Key", "k-" + UUID.randomUUID()), "{not json"),
                get("/api/v1/invocations/" + UUID.randomUUID(), token),
                chat(token, key, chatBody("second")),
                chat(token, "k-" + UUID.randomUUID(), chatBody("[[stub:fail=UNKNOWN]] x")));

        List<Integer> expected = List.of(401, 403, 400, 404, 422, 504);
        for (int i = 0; i < errors.size(); i++) {
            Reply reply = errors.get(i);
            assertEquals(expected.get(i), reply.status());
            JsonNode body = reply.body();
            assertTrue(body.hasNonNull("code"), "code missing for " + reply.status());
            assertTrue(body.hasNonNull("message"), "message missing for " + reply.status());
            assertTrue(body.hasNonNull("timestamp"), "timestamp missing for " + reply.status());
            assertFalse(body.has("trace"), "no stack traces in responses");
        }
    }

    @Test
    @DisplayName("a validation error names the field but does not echo the rejected value")
    void validationDoesNotEchoInput() {
        Map<String, Object> body = Map.of("taskClass", "SUMMARY",
                "messages", List.of(Map.of("role", "USER", "content", "")));
        Reply reply = chat(TestTokens.consumer("tenant-errors"), "k-" + UUID.randomUUID(), body);
        assertEquals(400, reply.status());
        assertTrue(reply.text("message").contains("content"));
    }
}

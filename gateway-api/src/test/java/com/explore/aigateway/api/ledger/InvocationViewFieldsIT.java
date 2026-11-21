// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.ledger;

import com.explore.aigateway.api.support.AbstractApiIT;
import com.explore.aigateway.api.support.TestTokens;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** Platform Q2.4/Q2.5: the ledger lookup a consumer uses to reconcile shows the data level and first-token time. */
@DisplayName("GET /api/v1/invocations/{id}: data_sensitivity and first_token_ms")
class InvocationViewFieldsIT extends AbstractApiIT {

    @Test
    @DisplayName("a card number in the prompt is recorded as RESTRICTED; a plain prompt carries no first-token time")
    void showsSensitivityLevelAndNoFirstTokenForNonStream() {
        String tenant = "tenant-view-" + UUID.randomUUID();
        String token = TestTokens.consumer(tenant);

        Reply plain = chat(token, "v-" + UUID.randomUUID(), chatBody("hello"));
        assertEquals(200, plain.status());
        Reply plainView = get("/api/v1/invocations/" + plain.text("invocationId"), token);
        assertEquals(200, plainView.status());
        assertNotNull(plainView.text("dataSensitivity"));
        assertFalse(plainView.body().has("firstTokenMs"), "non-stream rows have no first-token time");

        Reply card = chat(token, "v-" + UUID.randomUUID(), chatBody("dispute on card 4111 1111 1111 1111"));
        Reply cardView = get("/api/v1/invocations/" + card.text("invocationId"), token);
        assertEquals("RESTRICTED", cardView.text("dataSensitivity"));
    }

    @Test
    @DisplayName("taskClass EMBEDDING over /chat: result recorded (observed, not assumed)")
    void embeddingOverChat() {
        String tenant = "tenant-emb-" + UUID.randomUUID();
        Reply r = chat(TestTokens.consumer(tenant), "e-" + UUID.randomUUID(),
                Map.of("taskClass", "EMBEDDING", "messages", List.of(Map.of("role", "USER", "content", "vector me"))));
        System.out.println("EMBEDDING over /chat -> " + r.status() + " " + r.body());
        assertFalse(r.status() >= 500, "never a server error");
    }
}

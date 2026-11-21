// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.outbox;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The schema rules in EVENTS.md section 7, on the producer side (plan 8.5). Within a topic version a field may be
 * added (optional) but never removed, renamed or retyped: those need a new topic version. The frozen sets below
 * are what {@code gateway.calls.v1} and {@code gateway.prompt-lifecycle.v1} published when Phase 8 shipped.
 * Removing a key from a builder, or changing its kind, fails here before any consumer finds out.
 */
@DisplayName("Event schema compatibility within a version")
class EventSchemaCompatibilityTest {

    private static final Set<String> CALLS_V1 = Set.of(
            "ledgerId", "status", "taskClass", "modelKey", "provider", "isFallback",
            "promptId", "promptVersion", "resolvedPromptHash", "policyVersion",
            "inputTokens", "outputTokens", "cachedInputTokens", "usageSource",
            "estimatedCostUsd", "actualCostUsd", "pricingVersion", "region",
            "gatewayLatencyMs", "providerLatencyMs", "cacheTier", "executionCertainty");

    private static final Set<String> PROMPT_LIFECYCLE_V1 = Set.of(
            "promptId", "fromVersion", "toVersion", "candidateChecksum", "evalRunId", "promotedBy",
            "refusalReason", "activeVersion");

    @Test
    @DisplayName("no v1 field has been removed or renamed")
    void noFieldRemoved() {
        Set<String> missing = new HashSet<>(CALLS_V1);
        missing.removeAll(OutboxEvents.CALL_KEYS);
        assertTrue(missing.isEmpty(), "removed from gateway.calls.v1 (needs gateway.calls.v2): " + missing);
        missing = new HashSet<>(PROMPT_LIFECYCLE_V1);
        missing.removeAll(OutboxEvents.PROMPT_KEYS);
        assertTrue(missing.isEmpty(), "removed from gateway.prompt-lifecycle.v1: " + missing);
    }

    @Test
    @DisplayName("no v1 field has changed kind")
    void noFieldRetyped() {
        assertEquals(EventFieldKind.DECIMAL_STRING, EventPayloadPolicy.FIELDS.get("actualCostUsd"));
        assertEquals(EventFieldKind.DECIMAL_STRING, EventPayloadPolicy.FIELDS.get("estimatedCostUsd"));
        assertEquals(EventFieldKind.INTEGER, EventPayloadPolicy.FIELDS.get("inputTokens"));
        assertEquals(EventFieldKind.INTEGER, EventPayloadPolicy.FIELDS.get("outputTokens"));
        assertEquals(EventFieldKind.UUID_STRING, EventPayloadPolicy.FIELDS.get("ledgerId"));
        assertEquals(EventFieldKind.ENUM_NAME, EventPayloadPolicy.FIELDS.get("status"));
        assertEquals(EventFieldKind.BOOLEAN, EventPayloadPolicy.FIELDS.get("isFallback"));
    }

    @Test
    @DisplayName("the topic names carry the version, as the envelope does")
    void topicVersioned() {
        assertTrue(OutboxEvents.CALLS_TOPIC.endsWith(".v1"));
        assertTrue(OutboxEvents.PROMPT_LIFECYCLE_TOPIC.endsWith(".v1"));
    }
}

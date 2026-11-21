// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.outbox;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.explore.aigateway.core.outbox.EventFieldKind.BOOLEAN;
import static com.explore.aigateway.core.outbox.EventFieldKind.DECIMAL_STRING;
import static com.explore.aigateway.core.outbox.EventFieldKind.ENUM_NAME;
import static com.explore.aigateway.core.outbox.EventFieldKind.IDENTIFIER;
import static com.explore.aigateway.core.outbox.EventFieldKind.INTEGER;
import static com.explore.aigateway.core.outbox.EventFieldKind.SHA256_HEX;
import static com.explore.aigateway.core.outbox.EventFieldKind.UUID_STRING;

/**
 * The gate an event passes before it leaves Postgres for the broker (ADR-8, plan 8.3).
 * <p>
 * {@link OutboxEvents} refuses keys that are not on its allow-lists when an event is built. This checks the
 * <em>values</em> as well, at the point of publication: every key must have a declared {@link EventFieldKind}
 * and every value must match it. An event that fails is never published; the relay poisons its row at once, so
 * an operator sees it, rather than retrying something that can never become safe.
 * <p>
 * Why check at the relay and not only when the row is written: the outbox row is written in the ledger's
 * transaction, and refusing there would fail a call that has already been charged. Refusing to publish costs
 * nothing but a delayed rollup and an alert.
 */
public final class EventPayloadPolicy {

    /** Every field any event may carry, and what it may hold. A key missing here cannot be published. */
    public static final Map<String, EventFieldKind> FIELDS = Map.ofEntries(
            // gateway.call.recorded
            Map.entry("ledgerId", UUID_STRING),
            Map.entry("status", ENUM_NAME),
            Map.entry("taskClass", ENUM_NAME),
            Map.entry("modelKey", IDENTIFIER),
            Map.entry("provider", ENUM_NAME),
            Map.entry("isFallback", BOOLEAN),
            Map.entry("promptId", IDENTIFIER),
            Map.entry("promptVersion", INTEGER),
            Map.entry("resolvedPromptHash", SHA256_HEX),
            Map.entry("policyVersion", IDENTIFIER),
            Map.entry("inputTokens", INTEGER),
            Map.entry("outputTokens", INTEGER),
            Map.entry("cachedInputTokens", INTEGER),
            Map.entry("usageSource", ENUM_NAME),
            Map.entry("estimatedCostUsd", DECIMAL_STRING),
            Map.entry("actualCostUsd", DECIMAL_STRING),
            Map.entry("pricingVersion", IDENTIFIER),
            Map.entry("region", IDENTIFIER),
            Map.entry("gatewayLatencyMs", INTEGER),
            Map.entry("providerLatencyMs", INTEGER),
            Map.entry("cacheTier", ENUM_NAME),
            Map.entry("executionCertainty", ENUM_NAME),
            Map.entry("dataSensitivity", ENUM_NAME),
            // gateway.prompt-lifecycle.v1
            Map.entry("fromVersion", INTEGER),
            Map.entry("toVersion", INTEGER),
            Map.entry("activeVersion", INTEGER),
            Map.entry("candidateChecksum", SHA256_HEX),
            Map.entry("evalRunId", UUID_STRING),
            Map.entry("promotedBy", IDENTIFIER),
            Map.entry("refusalReason", ENUM_NAME));

    private EventPayloadPolicy() {
    }

    /**
     * The reasons this event may not be published; empty when it may. Reasons name the key and the expected
     * kind, never the value, because the value is exactly what might be unsafe to log.
     */
    public static List<String> violations(OutboxEvent event) {
        List<String> problems = new ArrayList<>();
        if (!IDENTIFIER.accepts(event.eventType()) || !IDENTIFIER.accepts(event.topic())) {
            problems.add("eventType is not an identifier");
        }
        if (!IDENTIFIER.accepts(event.tenantId())) {
            problems.add("tenantId is not an identifier");
        }
        for (Map.Entry<String, Object> field : event.payload().entrySet()) {
            EventFieldKind kind = FIELDS.get(field.getKey());
            if (kind == null) {
                problems.add(field.getKey() + ": no declared kind");
            } else if (!kind.accepts(field.getValue())) {
                problems.add(field.getKey() + ": not a valid " + kind);
            }
        }
        return problems;
    }
}

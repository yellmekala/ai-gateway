// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.outbox;

import com.explore.aigateway.core.ledger.LedgerEntry;
import com.explore.aigateway.core.prompt.PromotionDecision;
import com.explore.aigateway.core.prompt.PromptVersion;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Builds outbox events from facts that have already been decided. Payloads follow
 * {@code docs/EVENTS.md}; each builder declares the keys it may emit, and {@link #check} refuses
 * anything outside that list. A field that could carry free text has to be added here on purpose,
 * where the privacy question is impossible to miss.
 */
public final class OutboxEvents {

    public static final String CALLS_TOPIC = "gateway.calls.v1";
    public static final String PROMPT_LIFECYCLE_TOPIC = "gateway.prompt-lifecycle.v1";

    public static final String CALL_RECORDED = "gateway.call.recorded";
    public static final String PROMPT_PROMOTED = "gateway.prompt.promoted";
    public static final String PROMPT_ROLLED_BACK = "gateway.prompt.rolled-back";
    public static final String PROMPT_PROMOTION_REFUSED = "gateway.prompt.promotion.refused";

    /** Note what is not here: no routing reason, no subject, no idempotency key, no text of any kind. */
    public static final Set<String> CALL_KEYS = Set.of(
            "ledgerId", "status", "taskClass", "modelKey", "provider", "isFallback",
            "promptId", "promptVersion", "resolvedPromptHash", "policyVersion",
            "inputTokens", "outputTokens", "cachedInputTokens", "usageSource",
            "estimatedCostUsd", "actualCostUsd", "pricingVersion", "region",
            "gatewayLatencyMs", "providerLatencyMs", "cacheTier", "executionCertainty",
            // Added within v1 (13.2): optional, an enum name, never a matched value.
            "dataSensitivity");

    public static final Set<String> PROMPT_KEYS = Set.of(
            "promptId", "fromVersion", "toVersion", "candidateChecksum", "evalRunId", "promotedBy",
            "refusalReason", "activeVersion");

    private OutboxEvents() {
    }

    public static OutboxEvent callRecorded(LedgerEntry entry) {
        Map<String, Object> p = new LinkedHashMap<>();
        put(p, "ledgerId", entry.id().toString());
        put(p, "status", entry.status().name());
        put(p, "taskClass", entry.taskClass().name());
        put(p, "modelKey", entry.modelKey());
        put(p, "provider", entry.provider());
        put(p, "isFallback", entry.fallback());
        put(p, "promptId", entry.promptId());
        put(p, "promptVersion", entry.promptVersion());
        put(p, "resolvedPromptHash", entry.resolvedPromptHash());
        put(p, "policyVersion", entry.policyVersion());
        put(p, "inputTokens", entry.inputTokens());
        put(p, "outputTokens", entry.outputTokens());
        put(p, "cachedInputTokens", entry.cachedInputTokens());
        put(p, "usageSource", entry.usageSource().name());
        put(p, "estimatedCostUsd", money(entry.estimatedCostUsd()));
        put(p, "actualCostUsd", money(entry.actualCostUsd()));
        put(p, "pricingVersion", entry.pricingVersion());
        put(p, "region", entry.region());
        put(p, "gatewayLatencyMs", entry.gatewayLatencyMs());
        put(p, "providerLatencyMs", entry.providerLatencyMs());
        put(p, "cacheTier", entry.cacheTier());
        put(p, "executionCertainty", entry.executionCertainty().name());
        put(p, "dataSensitivity", entry.dataSensitivity() == null ? null : entry.dataSensitivity().name());
        check(p, CALL_KEYS);
        return new OutboxEvent(UUID.randomUUID(), entry.tenantId(), "invocation", entry.id(), CALLS_TOPIC,
                CALL_RECORDED, 1, entry.correlationId(), p, entry.createdAt());
    }

    public static OutboxEvent promptActivated(PromptVersion target, PromotionDecision.Allowed decision,
                                              String actor, Instant at) {
        Map<String, Object> p = new LinkedHashMap<>();
        put(p, "promptId", target.promptId());
        put(p, "fromVersion", decision.fromVersion());
        put(p, "toVersion", target.version());
        put(p, "candidateChecksum", target.checksum());
        put(p, "evalRunId", decision.evalRunId() == null ? null : decision.evalRunId().toString());
        put(p, "promotedBy", actor);
        check(p, PROMPT_KEYS);
        String type = decision.kind() == PromotionDecision.Kind.ROLLED_BACK ? PROMPT_ROLLED_BACK : PROMPT_PROMOTED;
        return new OutboxEvent(UUID.randomUUID(), target.tenantId(), "prompt_version", target.id(),
                PROMPT_LIFECYCLE_TOPIC, type, 1, null, p, at);
    }

    public static OutboxEvent promotionRefused(PromptVersion target, PromotionDecision.Refused refusal,
                                               String actor, Instant at) {
        Map<String, Object> p = new LinkedHashMap<>();
        put(p, "promptId", target.promptId());
        put(p, "toVersion", target.version());
        put(p, "activeVersion", refusal.activeVersion());
        put(p, "refusalReason", refusal.reason().name());
        put(p, "promotedBy", actor);
        check(p, PROMPT_KEYS);
        return new OutboxEvent(UUID.randomUUID(), target.tenantId(), "prompt_version", target.id(),
                PROMPT_LIFECYCLE_TOPIC, PROMPT_PROMOTION_REFUSED, 1, null, p, at);
    }

    private static void put(Map<String, Object> payload, String key, Object value) {
        if (value != null) {
            payload.put(key, value);
        }
    }

    /** Decimal strings, as in EVENTS.md: a JSON number would invite consumers to parse money as a double. */
    private static String money(BigDecimal amount) {
        return amount == null ? null : amount.toPlainString();
    }

    static void check(Map<String, Object> payload, Set<String> allowed) {
        for (String key : payload.keySet()) {
            if (!allowed.contains(key)) {
                throw new IllegalStateException("Outbox payload key '" + key + "' is not on the allow-list");
            }
        }
    }
}

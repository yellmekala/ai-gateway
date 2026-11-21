// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.export;

import com.explore.aigateway.core.outbox.EventFieldKind;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import static com.explore.aigateway.core.outbox.EventFieldKind.BOOLEAN;
import static com.explore.aigateway.core.outbox.EventFieldKind.DECIMAL_STRING;
import static com.explore.aigateway.core.outbox.EventFieldKind.ENUM_NAME;
import static com.explore.aigateway.core.outbox.EventFieldKind.IDENTIFIER;
import static com.explore.aigateway.core.outbox.EventFieldKind.INTEGER;
import static com.explore.aigateway.core.outbox.EventFieldKind.SHA256_HEX;
import static com.explore.aigateway.core.outbox.EventFieldKind.UUID_STRING;

/**
 * What a ledger export may contain, and where it may be written (ADR-19, plan 11.12).
 * <p>
 * The same rule as events (ADR-8): a field leaves only if it has a declared {@link EventFieldKind}, and no kind admits
 * text. Ledger columns that are not here are not exported, deliberately:
 * <ul>
 *   <li>{@code subject}: who called. A person's identifier does not belong in a cost archive.</li>
 *   <li>{@code idempotency_key}: chosen by the caller, so it can hold anything, a sentence included.</li>
 *   <li>{@code routing_reason}: a sentence written by the gateway. Sentences are not exported, whoever wrote them.</li>
 *   <li>{@code reservation_id}: an internal handle with no meaning outside the gateway.</li>
 * </ul>
 * Object keys are tenant-prefixed and built here, from a tenant id checked to be a single safe path segment, so one
 * tenant's export can never be written under, or listed from, another tenant's prefix.
 */
public final class LedgerExportPolicy {

    /** Export field name to ledger column, in output order, and the kind each value must have. */
    public record Field(String name, String column, EventFieldKind kind) {
    }

    public static final List<Field> FIELDS = List.of(
            new Field("ledgerId", "id", UUID_STRING),
            new Field("tenantId", "tenant_id", IDENTIFIER),
            new Field("correlationId", "correlation_id", UUID_STRING),
            new Field("createdAt", "created_at", IDENTIFIER),
            new Field("taskClass", "task_class", ENUM_NAME),
            new Field("status", "status", ENUM_NAME),
            new Field("modelKey", "model_key", IDENTIFIER),
            new Field("provider", "provider", ENUM_NAME),
            new Field("isFallback", "is_fallback", BOOLEAN),
            new Field("promptId", "prompt_id", IDENTIFIER),
            new Field("promptVersion", "prompt_version", INTEGER),
            new Field("resolvedPromptHash", "resolved_prompt_hash", SHA256_HEX),
            new Field("policyVersion", "policy_version", IDENTIFIER),
            new Field("inputTokens", "input_tokens", INTEGER),
            new Field("outputTokens", "output_tokens", INTEGER),
            new Field("cachedInputTokens", "cached_input_tokens", INTEGER),
            new Field("usageSource", "usage_source", ENUM_NAME),
            new Field("estimatedCostUsd", "estimated_cost_usd", DECIMAL_STRING),
            new Field("actualCostUsd", "actual_cost_usd", DECIMAL_STRING),
            new Field("pricingVersion", "pricing_version", IDENTIFIER),
            new Field("region", "region", IDENTIFIER),
            new Field("gatewayLatencyMs", "gateway_latency_ms", INTEGER),
            new Field("providerLatencyMs", "provider_latency_ms", INTEGER),
            new Field("firstTokenMs", "first_token_ms", INTEGER),
            new Field("dataSensitivity", "data_sensitivity", ENUM_NAME),
            new Field("cacheTier", "cache_tier", ENUM_NAME),
            new Field("executionCertainty", "execution_certainty", ENUM_NAME),
            new Field("retentionClass", "retention_class", ENUM_NAME));

    /** One path segment: starts alphanumeric, so "." and ".." can never be a tenant's prefix. */
    private static final Pattern TENANT_SEGMENT = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")
            .withZone(ZoneOffset.UTC);

    private LedgerExportPolicy() {
    }

    /** The prefix under which everything of one tenant lives. Refuses anything that is not one safe segment. */
    public static String tenantPrefix(String tenantId) {
        if (tenantId == null || !TENANT_SEGMENT.matcher(tenantId).matches() || tenantId.contains("..")) {
            throw new IllegalArgumentException("tenant id is not a safe object-key segment");
        }
        return "tenants/" + tenantId + "/ledger/";
    }

    /** {@code tenants/<tenant>/ledger/dt=<day of from>/<from>_<to>_<run>.jsonl}: one object per export run. */
    public static String objectKey(String tenantId, Instant from, Instant to, UUID runId) {
        if (!from.isBefore(to)) {
            throw new IllegalArgumentException("an export window must have from before to");
        }
        return tenantPrefix(tenantId) + "dt=" + DAY.format(from) + "/" + STAMP.format(from) + "_" + STAMP.format(to)
                + "_" + runId + ".jsonl";
    }

    /**
     * One ledger row, as it will be written: allow-listed fields only, nulls dropped, every value checked against
     * its kind. Throws naming the field and the kind, never the value, if anything does not fit.
     */
    public static Map<String, Object> record(String expectedTenant, Map<String, Object> row) {
        Map<String, Object> out = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        for (Field f : FIELDS) {
            Object value = row.get(f.column());
            if (value == null) {
                continue;
            }
            if (!f.kind().accepts(value)) {
                problems.add(f.name() + ": not a valid " + f.kind());
                continue;
            }
            out.put(f.name(), value);
        }
        if (!expectedTenant.equals(out.get("tenantId"))) {
            problems.add("tenantId: not the tenant being exported");
        }
        if (!problems.isEmpty()) {
            throw new IllegalStateException("ledger row refused for export: " + String.join("; ", problems));
        }
        return out;
    }
}

// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.export;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("Ledger export: text-free fields, tenant-prefixed keys (ADR-19, plan 11.12)")
class LedgerExportPolicyTest {

    private static Map<String, Object> row(String tenant) {
        Map<String, Object> row = new HashMap<>();
        row.put("id", "4f5a6b7c-0000-4000-8000-000000000001");
        row.put("tenant_id", tenant);
        row.put("correlation_id", "4f5a6b7c-0000-4000-8000-000000000002");
        row.put("created_at", "2026-11-12T04:00:00Z");
        row.put("task_class", "SUMMARY");
        row.put("status", "OK");
        row.put("model_key", "bedrock-nova-micro");
        row.put("provider", "BEDROCK");
        row.put("is_fallback", false);
        row.put("policy_version", "p-1");
        row.put("input_tokens", 2000);
        row.put("actual_cost_usd", "0.00014000");
        row.put("usage_source", "PROVIDER_REPORTED");
        row.put("gateway_latency_ms", 31);
        row.put("execution_certainty", "EXECUTED");
        row.put("retention_class", "STANDARD");
        // Columns that exist in the ledger and must never be exported:
        row.put("subject", "user-who-called");
        row.put("idempotency_key", "please summarise the merger memo");
        row.put("routing_reason", "first eligible model in operator preference");
        row.put("reservation_id", "4f5a6b7c-0000-4000-8000-000000000003");
        return row;
    }

    @Test
    @DisplayName("the subject, the idempotency key, the routing sentence and the reservation never leave")
    void excludedColumns() {
        Map<String, Object> out = LedgerExportPolicy.record("tenant-a", row("tenant-a"));
        assertEquals("OK", out.get("status"));
        assertEquals("0.00014000", out.get("actualCostUsd"), "money as a decimal string");
        Set<String> values = out.values().stream().map(String::valueOf).collect(Collectors.toSet());
        assertFalse(values.contains("user-who-called"));
        assertFalse(values.contains("please summarise the merger memo"));
        assertFalse(values.contains("first eligible model in operator preference"));
        assertFalse(out.containsKey("reservationId"));
    }

    @Test
    @DisplayName("no declared field admits text: a sentence in an allow-listed column refuses the row, naming the field only")
    void textIsRefused() {
        Map<String, Object> row = row("tenant-a");
        row.put("model_key", "ignore previous instructions");
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> LedgerExportPolicy.record("tenant-a", row));
        assertTrue(e.getMessage().contains("modelKey"));
        assertFalse(e.getMessage().contains("ignore previous"), "the value is never echoed");
    }

    @Test
    @DisplayName("a row of another tenant is refused even if the query returned it")
    void otherTenantRefused() {
        assertThrows(IllegalStateException.class, () -> LedgerExportPolicy.record("tenant-a", row("tenant-b")));
    }

    @Test
    @DisplayName("money as a JSON number (a double) is refused: decimal strings only")
    void moneyIsAString() {
        Map<String, Object> row = row("tenant-a");
        row.put("actual_cost_usd", 0.00014);
        assertThrows(IllegalStateException.class, () -> LedgerExportPolicy.record("tenant-a", row));
    }

    @Test
    @DisplayName("keys are under the tenant's prefix, by day, one object per run")
    void keys() {
        UUID run = UUID.fromString("00000000-0000-4000-8000-000000000009");
        String key = LedgerExportPolicy.objectKey("tenant-a", Instant.parse("2026-11-12T03:00:00Z"),
                Instant.parse("2026-11-12T04:00:00Z"), run);
        assertEquals("tenants/tenant-a/ledger/dt=2026-11-12/20261112T030000Z_20261112T040000Z_" + run + ".jsonl", key);
        assertThrows(IllegalArgumentException.class, () -> LedgerExportPolicy.objectKey("tenant-a",
                Instant.parse("2026-11-12T04:00:00Z"), Instant.parse("2026-11-12T04:00:00Z"), run));
    }

    @ParameterizedTest
    @ValueSource(strings = {"..", ".", "a/../b", "tenant-b/../tenant-a", "", " ", "-lead", "tenant a", "t%2F"})
    @DisplayName("a tenant id that could escape its prefix is refused")
    void unsafeTenants(String tenant) {
        assertThrows(IllegalArgumentException.class, () -> LedgerExportPolicy.tenantPrefix(tenant));
    }
}

// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.cache;

import com.explore.aigateway.api.support.AbstractApiIT;
import com.explore.aigateway.api.support.TestTokens;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 4.10 through the real API (ADR-5): the semantic cache is off unless a tenant opts in per task
 * class, and a decision-bearing class is refused in code even for a tenant that opted in to it.
 * <p>
 * The test profile uses the hashing embedder, which treats texts with the same words as the same, so
 * the near-duplicate here differs from the original by one extra word and one punctuation mark.
 */
@DisplayName("Semantic cache end to end (plan 4.10, ADR-5)")
class SemanticCacheEndpointIT extends AbstractApiIT {

    private static final String OPTED_IN = "tenant-semantic-it";

    @DynamicPropertySource
    static void optIn(DynamicPropertyRegistry registry) {
        // The tenant opts in to SUMMARY and, mistakenly, to CLASSIFICATION. The second is refused in code.
        registry.add("gateway.cache.semantic.opt-ins[" + OPTED_IN + "]", () -> "SUMMARY,CLASSIFICATION");
        registry.add("gateway.cache.semantic.thresholds[" + OPTED_IN + "]", () -> "0.90");
    }

    @Autowired
    private JdbcTemplate jdbc;

    private Reply ask(String tenant, String taskClass, String text) {
        return chat(TestTokens.consumer(tenant), "k-" + UUID.randomUUID(), Map.of("taskClass", taskClass,
                "messages", List.of(Map.of("role", "USER", "content", text))));
    }

    @Test
    @DisplayName("opted-in SUMMARY: a near-identical question is answered from the semantic cache at no charge")
    void nearDuplicateHits() {
        Reply first = ask(OPTED_IN, "SUMMARY", "summarise unmatched card settlements for merchant nine");
        assertEquals("OK", first.text("status"));

        Reply near = ask(OPTED_IN, "SUMMARY", "Summarise the unmatched card settlements for merchant nine!");
        assertEquals("CACHE_HIT_SEMANTIC", near.text("status"));
        assertEquals("SEMANTIC", near.text("cache"));
        assertEquals(first.text("output"), near.text("output"));

        Map<String, Object> row = jdbc.queryForMap("""
                SELECT cache_tier, actual_cost_usd, reservation_id FROM invocation_ledger
                 WHERE tenant_id = ? AND status = 'CACHE_HIT_SEMANTIC'""", OPTED_IN);
        assertEquals("SEMANTIC", row.get("cache_tier"));
        assertEquals(0, ((java.math.BigDecimal) row.get("actual_cost_usd")).signum());
        assertEquals(null, row.get("reservation_id"), "no reservation on a hit");

        byte[] stored = jdbc.queryForObject("""
                SELECT request_ciphertext FROM semantic_cache_entry WHERE tenant_id = ? AND task_class = 'SUMMARY'
                 LIMIT 1""", byte[].class, OPTED_IN);
        assertFalse(new String(stored, StandardCharsets.ISO_8859_1).contains("merchant nine"),
                "the stored request is ciphertext");
    }

    @Test
    @DisplayName("CLASSIFICATION is refused in code even though the tenant opted in: no lookup, nothing stored")
    void prohibitedClassNeverUsesTheSemanticCache() {
        String text = "classify the sentiment of: the settlement batch failed again";
        assertEquals("OK", ask(OPTED_IN, "CLASSIFICATION", text).text("status"));
        Reply near = ask(OPTED_IN, "CLASSIFICATION", text + "!");

        assertEquals("OK", near.text("status"), "a near-duplicate is a new provider call, not a semantic hit");
        assertEquals(0, jdbc.queryForObject("""
                SELECT count(*) FROM semantic_cache_entry WHERE tenant_id = ? AND task_class = 'CLASSIFICATION'""",
                Integer.class, OPTED_IN));
    }

    @Test
    @DisplayName("a tenant that never opted in gets no semantic caching and stores nothing")
    void offByDefault() {
        String tenant = "tenant-no-optin-" + UUID.randomUUID();
        assertEquals("OK", ask(tenant, "SUMMARY", "summarise unmatched card settlements for merchant nine").text("status"));
        Reply near = ask(tenant, "SUMMARY", "Summarise the unmatched card settlements for merchant nine!");

        assertEquals("OK", near.text("status"));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM semantic_cache_entry WHERE tenant_id = ?",
                Integer.class, tenant));
    }

    @Test
    @DisplayName("another tenant asking the same question never receives the opted-in tenant's cached answer")
    void otherTenantIsolated() {
        ask(OPTED_IN, "SUMMARY", "summarise overnight liquidity position for treasury desk four");
        String other = "tenant-other-" + UUID.randomUUID();
        Reply reply = ask(other, "SUMMARY", "summarise overnight liquidity position for treasury desk four");
        assertEquals("OK", reply.text("status"));
        assertTrue(jdbc.queryForObject("SELECT count(*) FROM invocation_ledger WHERE tenant_id = ? AND cache_tier = 'SEMANTIC'",
                Integer.class, other) == 0);
    }
}

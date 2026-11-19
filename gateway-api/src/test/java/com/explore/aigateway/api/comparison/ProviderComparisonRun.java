// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.comparison;

import com.explore.aigateway.api.support.AbstractApiIT;
import com.explore.aigateway.api.support.TestTokens;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Plan 11.9: one provider's half of the comparison. Each subclass starts the gateway with one model routed, sends
 * the fixed question set through {@code POST /api/v1/chat}, and summarises <em>this run's ledger rows</em>, never the
 * HTTP responses, for every figure. The answers are used only for the property check and are written nowhere.
 * <p>
 * Output: {@code target/comparison/<model>.md}, one table row. Rows from live runs are merged by hand into
 * {@code docs/evidence/phase11/provider-comparison.md}, with the date and the hardware.
 */
public abstract class ProviderComparisonRun extends AbstractApiIT {

    /** True when the provider is a local fake: the row is labelled as a harness check, not a measurement. */
    protected abstract boolean fake();

    @Test
    void compare() throws IOException {
        String tenant = "tenant-compare-" + UUID.randomUUID();
        String token = TestTokens.consumer(tenant);
        int passed = 0;
        for (ComparisonQuestions.Question q : ComparisonQuestions.QUESTIONS) {
            Map<String, Object> body = Map.of("taskClass", q.taskClass(),
                    "messages", List.of(Map.of("role", "USER", "content", q.text())),
                    "settings", Map.of("temperature", 0, "maxOutputTokens", 40));
            Reply reply = chat(token, "cmp-" + q.id() + "-" + UUID.randomUUID(), body);
            assertEquals(200, reply.status(), () -> q.id() + " failed: " + reply.text("code"));
            String output = reply.text("output");
            if (output != null && output.toLowerCase(Locale.ROOT).contains(q.expected())) {
                passed++;
            }
        }

        List<Map<String, Object>> rows = evidenceJdbc.queryForList("""
                SELECT status, model_key, provider, pricing_version, input_tokens, output_tokens, actual_cost_usd,
                       gateway_latency_ms, provider_latency_ms
                  FROM invocation_ledger WHERE tenant_id = ? ORDER BY created_at
                """, tenant);
        assertEquals(ComparisonQuestions.QUESTIONS.size(), rows.size(), "one ledger row per question");

        int ok = 0;
        long in = 0;
        long out = 0;
        BigDecimal cost = BigDecimal.ZERO;
        List<Integer> gateway = new ArrayList<>();
        List<Integer> provider = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            ok += "OK".equals(r.get("status")) ? 1 : 0;
            in += ((Number) r.get("input_tokens")).longValue();
            out += ((Number) r.get("output_tokens")).longValue();
            cost = cost.add((BigDecimal) r.get("actual_cost_usd"));
            gateway.add(((Number) r.get("gateway_latency_ms")).intValue());
            provider.add(((Number) r.get("provider_latency_ms")).intValue());
        }
        assertEquals(rows.size(), ok, "every row OK");
        Map<String, Object> first = rows.get(0);
        ComparisonReport.Summary summary = new ComparisonReport.Summary((String) first.get("model_key"),
                (String) first.get("provider"), (String) first.get("pricing_version"), fake(), rows.size(), ok, passed,
                in, out, cost, ComparisonReport.p50(gateway), gateway.stream().max(Integer::compare).orElseThrow(),
                ComparisonReport.p50(provider), provider.stream().max(Integer::compare).orElseThrow());

        Path dir = Path.of("target", "comparison");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve(summary.modelKey() + ".md"), ComparisonReport.render(List.of(summary)),
                StandardCharsets.UTF_8);
    }
}

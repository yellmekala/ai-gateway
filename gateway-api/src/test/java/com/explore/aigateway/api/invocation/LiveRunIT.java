// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.invocation;

import com.explore.aigateway.api.support.AbstractApiIT;
import com.explore.aigateway.api.support.TestTokens;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * PROPOSED item 3.8: a live run against the real provider. Costs money.
 * <p>
 * Tagged {@code openai} and excluded from the default build (the root pom sets
 * {@code it.excludedGroups=openai}), and also skipped unless {@code OPENAI_API_KEY} is set, so CI
 * stays green with no keys (3.7). The key is read from the environment only.
 * <p>
 * A fixed question set goes through the whole gateway, {@code POST /api/v1/chat} included. Every
 * figure in the report is read back from this run's ledger rows, not from the HTTP responses. Each
 * answer is checked with a deterministic property (an expected substring) and written, with the
 * figures, to {@code target/live-run/} for hand scoring. That directory is git-ignored: model
 * output stays out of the repository and out of the logs.
 */
@Tag("openai")
@EnabledIfEnvironmentVariable(named = "OPENAI_API_KEY", matches = ".+",
        disabledReason = "Set OPENAI_API_KEY to run the live provider run (costs money)")
@ActiveProfiles("real-provider")
@DisplayName("Live run against the real provider (plan 3.8, opt-in)")
class LiveRunIT extends AbstractApiIT {

    /** Fixed question set. Short answers, so the run stays cheap and the property checks stay simple. */
    private record Question(String id, String taskClass, String text, String expected) {
    }

    private static final List<Question> QUESTIONS = List.of(
            new Question("q1-arith", "REASONING",
                    "What is 17 multiplied by 23? Reply with the number only.", "391"),
            new Question("q2-capital", "SUMMARY",
                    "What is the capital city of Japan? Reply with one word.", "tokyo"),
            new Question("q3-classify", "CLASSIFICATION",
                    "Classify the sentiment of: 'The settlement batch failed again and nobody was told.' "
                            + "Reply with exactly one word: POSITIVE, NEGATIVE or NEUTRAL.", "negative"),
            new Question("q4-extract", "EXTRACTION",
                    "Extract the ISO currency code from: 'Wire of 1,250.00 EUR received on 3 March.' "
                            + "Reply with the code only.", "eur"),
            new Question("q5-summary", "SUMMARY",
                    "In at most ten words, say what a reconciliation break is in banking.", "match"),
            new Question("q6-reasoning", "REASONING",
                    "A ledger shows debits of 120 and credits of 95. What is the net balance? "
                            + "Reply with the signed number only, debits positive.", "25"));

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    @DisplayName("fixed question set: one OK row per question, provider-reported usage, priced at the seeded version")
    void liveRun() throws IOException {
        String tenant = "tenant-live-" + UUID.randomUUID();
        String token = TestTokens.consumer(tenant);
        List<String> answers = new ArrayList<>();
        int passed = 0;

        for (Question q : QUESTIONS) {
            Map<String, Object> body = Map.of("taskClass", q.taskClass(),
                    "messages", List.of(Map.of("role", "USER", "content", q.text())),
                    "settings", Map.of("temperature", 0, "maxOutputTokens", 40));
            Reply reply = chat(token, "live-" + q.id() + "-" + UUID.randomUUID(), body);
            assertEquals(200, reply.status(), () -> q.id() + " failed with status " + reply.status()
                    + " code " + reply.text("code"));
            String output = reply.text("output");
            assertNotNull(output, q.id() + " returned no output");
            boolean ok = output.toLowerCase(Locale.ROOT).contains(q.expected());
            if (ok) {
                passed++;
            }
            answers.add("| " + q.id() + " | " + q.taskClass() + " | `" + q.expected() + "` | "
                    + (ok ? "pass" : "FAIL") + " | " + output.replace("|", "/").replace("\n", " ").strip()
                    + " | _hand score_ |");
        }

        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT task_class, status, model_key, provider, usage_source, input_tokens, output_tokens,
                       cached_input_tokens, actual_cost_usd, estimated_cost_usd, pricing_version, region,
                       gateway_latency_ms, provider_latency_ms, execution_certainty, routing_reason
                  FROM invocation_ledger WHERE tenant_id = ? ORDER BY created_at
                """, tenant);
        assertEquals(QUESTIONS.size(), rows.size(), "one ledger row per question");

        BigDecimal totalActual = BigDecimal.ZERO;
        BigDecimal totalEstimated = BigDecimal.ZERO;
        long inTotal = 0;
        long outTotal = 0;
        List<Integer> gatewayMs = new ArrayList<>();
        List<Integer> providerMs = new ArrayList<>();
        StringBuilder rowTable = new StringBuilder();
        for (Map<String, Object> r : rows) {
            assertEquals("OK", r.get("status"));
            assertEquals("PROVIDER_REPORTED", r.get("usage_source"));
            assertEquals("openai-list-2024-07", r.get("pricing_version"));
            assertEquals("EXECUTED", r.get("execution_certainty"));
            BigDecimal actual = (BigDecimal) r.get("actual_cost_usd");
            BigDecimal estimated = (BigDecimal) r.get("estimated_cost_usd");
            totalActual = totalActual.add(actual);
            totalEstimated = totalEstimated.add(estimated);
            inTotal += ((Number) r.get("input_tokens")).longValue();
            outTotal += ((Number) r.get("output_tokens")).longValue();
            gatewayMs.add(((Number) r.get("gateway_latency_ms")).intValue());
            providerMs.add(((Number) r.get("provider_latency_ms")).intValue());
            rowTable.append("| ").append(r.get("task_class")).append(" | ").append(r.get("status"))
                    .append(" | ").append(r.get("input_tokens")).append(" | ").append(r.get("output_tokens"))
                    .append(" | ").append(r.get("cached_input_tokens"))
                    .append(" | ").append(estimated.toPlainString()).append(" | ").append(actual.toPlainString())
                    .append(" | ").append(r.get("gateway_latency_ms")).append(" | ").append(r.get("provider_latency_ms"))
                    .append(" | ").append(r.get("routing_reason")).append(" |\n");
        }

        String report = "# Live run " + Instant.now() + "\n\n"
                + "Model `" + rows.get(0).get("model_key") + "`, pricing version `" + rows.get(0).get("pricing_version")
                + "`, region `" + rows.get(0).get("region") + "`. Every figure below is read from the ledger.\n\n"
                + "## Ledger rows\n\n"
                + "| task | status | in | out | cached | estimated USD | actual USD | gateway ms | provider ms | routing |\n"
                + "|---|---|---|---|---|---|---|---|---|---|\n" + rowTable
                + "\n## Totals\n\n"
                + "- calls: " + rows.size() + "\n"
                + "- input tokens: " + inTotal + ", output tokens: " + outTotal + "\n"
                + "- estimated USD: " + totalEstimated.toPlainString() + "\n"
                + "- actual USD: " + totalActual.toPlainString() + "\n"
                + "- gateway latency ms (min/median/max): " + stats(gatewayMs) + "\n"
                + "- provider latency ms (min/median/max): " + stats(providerMs) + "\n"
                + "- property checks passed: " + passed + "/" + QUESTIONS.size() + "\n\n"
                + "## Answers (local only, for hand scoring; not committed)\n\n"
                + "| id | task | expected | property | answer | hand score |\n|---|---|---|---|---|---|\n"
                + String.join("\n", answers) + "\n";

        Path dir = Path.of("target", "live-run");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("live-run-report.md"), report, StandardCharsets.UTF_8);
    }

    private static String stats(List<Integer> values) {
        List<Integer> sorted = values.stream().sorted().toList();
        return sorted.get(0) + " / " + sorted.get(sorted.size() / 2) + " / " + sorted.get(sorted.size() - 1);
    }
}

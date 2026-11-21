// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.siblingconsumer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 11.8 golden path against a running gateway: the investigation's three calls, then the gateway's own ledger
 * (through the consumer's read endpoint) shows each one with its model and cost. Runs only with {@code GATEWAY_URL}
 * and {@code GATEWAY_TOKEN} set (for example the demo stack and a dev token); writes a summary of ids, statuses,
 * models and costs to {@code target/golden-path.md}, no model text.
 */
@EnabledIfEnvironmentVariable(named = "GATEWAY_URL", matches = ".+")
@EnabledIfEnvironmentVariable(named = "GATEWAY_TOKEN", matches = ".+")
@DisplayName("Sibling golden path through the gateway (plan 11.8)")
class GoldenPathIT {

    @Test
    void investigationAppearsInTheGatewayLedger() throws Exception {
        String url = System.getenv("GATEWAY_URL");
        String token = System.getenv("GATEWAY_TOKEN");
        Instant from = Instant.now().minusSeconds(5);
        GatewayChatModel model = new GatewayChatModel(url, () -> token, "SUMMARY", Duration.ofSeconds(60));

        String run = "golden-" + UUID.randomUUID();
        String breakLine = "Statement line 2026-11-03: wire 1,250.00 EUR from Northwind Ltd; ledger shows 1,205.00 EUR.";
        List<ReconInvestigation.Step> steps = new ReconInvestigation(model).investigate(run, breakLine);
        assertEquals(3, steps.size());

        // Re-running the same investigation replays: no new provider call, no new charge.
        List<ReconInvestigation.Step> again = new ReconInvestigation(model).investigate(run, breakLine);
        for (int i = 0; i < 3; i++) {
            assertEquals(steps.get(i).invocationId(), again.get(i).replayOf(),
                    "a replay names the call that ran; nothing new is sent or charged");
        }
        // The same keys with a different break are refused, not answered: a key names one logical step.
        GatewayCallException reused = org.junit.jupiter.api.Assertions.assertThrows(GatewayCallException.class,
                () -> new ReconInvestigation(model).investigate(run, "a different break"));
        assertEquals("IDEMPOTENCY_KEY_REUSED", reused.code());

        Instant to = Instant.now().plusSeconds(5);
        HttpResponse<String> page = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(url
                        + "/api/v1/invocations?limit=200&from=" + enc(from) + "&to=" + enc(to)))
                .header("Authorization", "Bearer " + token).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, page.statusCode());
        JsonNode rows = new ObjectMapper().readTree(page.body()).get("rows");
        Map<String, JsonNode> byId = new HashMap<>();
        rows.forEach(r -> byId.put(r.get("id").asText(), r));

        StringBuilder md = new StringBuilder("| step | invocation | status | model | provider | in | out | cost USD |\n"
                + "|---|---|---|---|---|---|---|---|\n");
        for (ReconInvestigation.Step s : steps) {
            JsonNode row = byId.get(s.invocationId());
            assertNotNull(row, "the gateway ledger has the consumer's call " + s.invocationId());
            assertEquals(s.taskClass(), row.get("taskClass").asText());
            assertTrue(row.hasNonNull("actualCostUsd"), "cost attributed to the consumer's tenant");
            md.append("| ").append(s.taskClass()).append(" | ").append(s.invocationId()).append(" | ")
                    .append(row.get("status").asText()).append(" | ").append(row.get("modelKey").asText()).append(" | ")
                    .append(row.get("provider").asText()).append(" | ").append(row.get("inputTokens").asText())
                    .append(" | ").append(row.get("outputTokens").asText()).append(" | ")
                    .append(row.get("actualCostUsd").asText()).append(" |\n");
        }
        Files.createDirectories(Path.of("target"));
        Files.writeString(Path.of("target", "golden-path.md"), md.toString(), StandardCharsets.UTF_8);
    }

    private static String enc(Instant i) {
        return URLEncoder.encode(i.toString(), StandardCharsets.UTF_8);
    }
}

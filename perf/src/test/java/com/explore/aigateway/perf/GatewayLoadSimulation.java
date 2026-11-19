// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.perf;

import io.gatling.javaapi.core.ChainBuilder;
import io.gatling.javaapi.core.PopulationBuilder;
import io.gatling.javaapi.core.ScenarioBuilder;
import io.gatling.javaapi.core.Simulation;
import io.gatling.javaapi.http.HttpProtocolBuilder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static io.gatling.javaapi.core.CoreDsl.StringBody;
import static io.gatling.javaapi.core.CoreDsl.exec;
import static io.gatling.javaapi.core.CoreDsl.jsonPath;
import static io.gatling.javaapi.core.CoreDsl.listFeeder;
import static io.gatling.javaapi.core.CoreDsl.rampUsers;
import static io.gatling.javaapi.core.CoreDsl.regex;
import static io.gatling.javaapi.core.CoreDsl.scenario;
import static io.gatling.javaapi.http.HttpDsl.http;
import static io.gatling.javaapi.http.HttpDsl.status;

/**
 * Plan 13.3: five scenarios against a running gateway on the stub provider, each with its own tenants so the ledger
 * rows of one scenario can be counted apart from the others.
 * <ul>
 *   <li>{@code cache_hit}: the same question over and over; after the first answer per tenant, exact cache hits.</li>
 *   <li>{@code stub_miss}: a different question every time, answered by the stub after a fixed delay.</li>
 *   <li>{@code budget_block}: a tenant whose budget is already spent; refused with 429 before cache and provider.</li>
 *   <li>{@code sensitivity_block}: a synthetic test card number with no model cleared for RESTRICTED in the routing
 *       list; refused with 422 at routing.</li>
 *   <li>{@code streaming}: a streamed answer of fixed chunk count and chunk delay; the time is to the last byte.</li>
 * </ul>
 * Each scenario ramps to {@code perf.users} concurrent users (connections) and holds there. Every request has a fresh
 * idempotency key. Tokens come from a file written by {@code perf/run.sh} (one line per tenant:
 * {@code scenario,tenant,token}); nothing here mints or signs anything.
 */
public class GatewayLoadSimulation extends Simulation {

    private static final String BASE = System.getProperty("perf.baseUrl", "http://localhost:8080");
    private static final int USERS = Integer.getInteger("perf.users", 12);
    private static final int RAMP_SECONDS = Integer.getInteger("perf.rampSeconds", 30);
    private static final int HOLD_SECONDS = Integer.getInteger("perf.holdSeconds", 60);
    private static final int STUB_DELAY_MS = Integer.getInteger("perf.stubDelayMs", 50);
    private static final int STREAM_CHUNKS = Integer.getInteger("perf.streamChunks", 10);
    private static final int CHUNK_DELAY_MS = Integer.getInteger("perf.chunkDelayMs", 5);

    private static final Map<String, List<Map<String, Object>>> TOKENS = readTokens();

    private static Map<String, List<Map<String, Object>>> readTokens() {
        String file = System.getProperty("perf.tokens");
        if (file == null || file.isBlank()) {
            throw new IllegalStateException("perf.tokens is required (perf/run.sh writes it)");
        }
        Map<String, List<Map<String, Object>>> byScenario = new LinkedHashMap<>();
        try {
            for (String line : Files.readAllLines(Path.of(file))) {
                if (line.isBlank()) {
                    continue;
                }
                String[] f = line.split(",", 3);
                byScenario.computeIfAbsent(f[0], k -> new ArrayList<>())
                        .add(Map.of("tenant", f[1], "token", f[2].trim()));
            }
        } catch (IOException e) {
            throw new IllegalStateException("cannot read " + file, e);
        }
        return byScenario;
    }

    /**
     * A unique, letters-only token. A UUID in a prompt can hold a long run of digits that passes the card detector's
     * Luhn check (about one in ten such runs), which would turn a plain request into a sensitivity refusal. The first
     * run of this test saw exactly that; the idempotency key, not the prompt, carries the UUID.
     */
    private static String token() {
        java.util.concurrent.ThreadLocalRandom r = java.util.concurrent.ThreadLocalRandom.current();
        StringBuilder b = new StringBuilder(16);
        for (int i = 0; i < 16; i++) {
            b.append((char) ('a' + r.nextInt(26)));
        }
        return b.toString();
    }

    private static String chatJson(String content) {
        return "{\"taskClass\":\"SUMMARY\",\"messages\":[{\"role\":\"USER\",\"content\":\"" + content + "\"}]}";
    }

    private final HttpProtocolBuilder protocol = http.baseUrl(BASE)
            .contentTypeHeader("application/json")
            .userAgentHeader("ai-gateway-perf");

    private ChainBuilder call(String name, String path, java.util.function.Function<io.gatling.javaapi.core.Session, String> body,
                              boolean stream, int expectedStatus) {
        var request = http(name).post(path)
                .header("Authorization", "Bearer #{token}")
                .header("Idempotency-Key", session -> "perf-" + UUID.randomUUID())
                .header("Accept", stream ? "text/event-stream" : "application/json")
                .body(StringBody(body))
                .check(status().is(expectedStatus));
        if (stream) {
            request = request.check(regex("event: ?completed").exists());
        } else if (expectedStatus == 200) {
            request = request.check(jsonPath("$.status").in("OK", "CACHE_HIT_EXACT"));
        }
        return exec(request);
    }

    private ScenarioBuilder scenarioFor(String name, ChainBuilder chain) {
        List<Map<String, Object>> tenants = TOKENS.get(name);
        if (tenants == null || tenants.isEmpty()) {
            throw new IllegalStateException("no tenants for scenario " + name);
        }
        // One virtual user is one keep-alive connection that sends requests back to back for the whole run. A user per
        // request opened a new connection each time, and Docker Desktop's loopback proxy refused a share of them
        // (the first complete run: 100% of the failures were "Connection refused" and none reached the gateway).
        return scenario(name).feed(listFeeder(tenants).circular())
                .during(Duration.ofSeconds(RAMP_SECONDS + HOLD_SECONDS)).on(chain);
    }

    /**
     * Users arrive evenly over the ramp; each then loops for ramp + hold seconds. Concurrency reaches the stated
     * number when the last user has arrived and stays there for the hold, then falls away as the first users finish.
     */
    private PopulationBuilder load(ScenarioBuilder scenario) {
        return scenario.injectOpen(rampUsers(USERS).during(Duration.ofSeconds(RAMP_SECONDS)));
    }

    {
        String delay = "[[stub:delay=" + STUB_DELAY_MS + "]] ";
        String streamShape = "[[stub:chunks=" + STREAM_CHUNKS + "]] [[stub:chunkdelay=" + CHUNK_DELAY_MS + "]] ";

        ScenarioBuilder cacheHit = scenarioFor("cache_hit", call("cache_hit", "/api/v1/chat",
                s -> chatJson(delay + "What is the settlement cycle for domestic transfers?"), false, 200));
        ScenarioBuilder stubMiss = scenarioFor("stub_miss", call("stub_miss", "/api/v1/chat",
                s -> chatJson(delay + "Summarise open break " + token()), false, 200));
        ScenarioBuilder budgetBlock = scenarioFor("budget_block", call("budget_block", "/api/v1/chat",
                s -> chatJson(delay + "Summarise open break " + token()), false, 429));
        ScenarioBuilder sensitivityBlock = scenarioFor("sensitivity_block", call("sensitivity_block", "/api/v1/chat",
                s -> chatJson(delay + "Dispute on card 4111 1111 1111 1111, ref " + UUID.randomUUID()), false, 422));
        ScenarioBuilder streaming = scenarioFor("streaming", call("streaming", "/api/v1/chat/stream",
                s -> chatJson(streamShape + "Stream a summary " + token()), true, 200));

        setUp(load(cacheHit), load(stubMiss), load(budgetBlock), load(sensitivityBlock), load(streaming))
                .protocols(protocol);
    }
}

// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.siblingconsumer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The consumer's adapter against a fake gateway: the wire contract, and the retry rule it hands the consumer. */
@DisplayName("GatewayChatModel: a Spring AI ChatModel backed by the gateway (plan 11.8)")
class GatewayChatModelTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private HttpServer server;
    private final List<String> bodies = new CopyOnWriteArrayList<>();
    private final List<String> keys = new CopyOnWriteArrayList<>();
    private final List<String> auth = new CopyOnWriteArrayList<>();
    private final AtomicReference<String> reply = new AtomicReference<>();
    private final AtomicReference<Integer> status = new AtomicReference<>(200);

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/chat", ex -> {
            bodies.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            keys.add(ex.getRequestHeaders().getFirst("Idempotency-Key"));
            auth.add(ex.getRequestHeaders().getFirst("Authorization"));
            byte[] out = reply.get().getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(status.get(), out.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(out);
            }
        });
        server.start();
        reply.set("""
                {"invocationId":"4f5a6b7c-0000-4000-8000-000000000001","correlationId":"c-1","status":"OK",
                 "output":"AMOUNT_MISMATCH","usage":{"inputTokens":40,"outputTokens":3,"source":"PROVIDER_REPORTED"}}""");
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private GatewayChatModel model() {
        return new GatewayChatModel("http://127.0.0.1:" + server.getAddress().getPort() + "/", () -> "token-1",
                "CLASSIFICATION", Duration.ofSeconds(5));
    }

    @Test
    @DisplayName("sends task class, roles and content, the bearer token and the key; never a model or a tenant")
    void wire() throws Exception {
        ChatResponse r = model().call(new Prompt(List.of(new SystemMessage("Classify."), new UserMessage("break 7"))),
                "run-1-classify");

        JsonNode body = JSON.readTree(bodies.get(0));
        assertEquals("CLASSIFICATION", body.get("taskClass").asText());
        assertEquals("SYSTEM", body.at("/messages/0/role").asText());
        assertEquals("break 7", body.at("/messages/1/content").asText());
        assertFalse(body.has("model"), "the consumer never picks a model (ADR-6)");
        assertFalse(body.has("tenantId"), "the tenant is in the token, never the body");
        assertEquals("run-1-classify", keys.get(0));
        assertEquals("Bearer token-1", auth.get(0));

        assertEquals("AMOUNT_MISMATCH", r.getResult().getOutput().getText());
        assertEquals("4f5a6b7c-0000-4000-8000-000000000001", r.getMetadata().getId());
        assertEquals(40, r.getMetadata().getUsage().getPromptTokens());
        assertEquals("OK", r.getMetadata().get("gateway.status"));
    }

    @Test
    @DisplayName("an unknown outcome is not retryable; a rate limit is; the error carries the code, not the body")
    void retryRule() {
        status.set(504);
        reply.set("{\"code\":\"UNKNOWN_OUTCOME\",\"message\":\"the provider may have run this call\"}");
        GatewayCallException unknown = assertThrows(GatewayCallException.class,
                () -> model().call(new Prompt(List.of(new UserMessage("x"))), "k1"));
        assertEquals("UNKNOWN_OUTCOME", unknown.code());
        assertFalse(unknown.retryable(), "a new key here would be a second charge");

        status.set(429);
        reply.set("{\"code\":\"RATE_LIMITED\",\"message\":\"slow down\"}");
        GatewayCallException limited = assertThrows(GatewayCallException.class,
                () -> model().call(new Prompt(List.of(new UserMessage("x"))), "k2"));
        assertTrue(limited.retryable());
        assertFalse(limited.getMessage().contains("slow down"));
    }

    @Test
    @DisplayName("the investigation makes three calls, three task classes, keys derived from the run id")
    void investigation() {
        List<ReconInvestigation.Step> steps = new ReconInvestigation(model()).investigate("run-9", "break 7");
        assertEquals(3, steps.size());
        assertEquals(List.of("run-9-classify", "run-9-extract", "run-9-summary"), keys);
        assertTrue(bodies.get(1).contains("\"EXTRACTION\""));
        assertTrue(bodies.get(2).contains("\"SUMMARY\""));
    }
}

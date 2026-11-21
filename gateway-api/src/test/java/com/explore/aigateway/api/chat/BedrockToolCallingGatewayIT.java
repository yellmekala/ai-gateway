// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.chat;

import com.explore.aigateway.api.support.AbstractApiIT;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * GW-2 residual, end to end: the D1.3.1 tool loop through the whole gateway, routed by the catalogue to
 * {@code bedrock-nova-micro}, through the real AWS SDK client to a local fake of Converse that answers with
 * {@code toolUse} and then text. No AWS account and no real credentials. Same assertions as the stub's
 * {@code ToolCallingIT} where they overlap: a tool-call finish, one ledger row per step, names and counts only.
 */
@ActiveProfiles("bedrock")
@DisplayName("Tool calling routed to Bedrock through the gateway, against a fake Converse (GW-2 residual)")
class BedrockToolCallingGatewayIT extends AbstractApiIT {

    private static final HttpServer CONVERSE;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final ConcurrentLinkedQueue<String> ANSWERS = new ConcurrentLinkedQueue<>();
    private static final List<String> RECEIVED = new CopyOnWriteArrayList<>();
    /** A value that must reach the model and the fake, and appear nowhere in the ledger. */
    private static final String SECRET_ARG = "needle-arg-7f3a91";
    private static final String SECRET_RESULT = "needle-result-4c20be";

    static {
        System.setProperty("aws.accessKeyId", "AKIAIOSFODNN7EXAMPLE");
        System.setProperty("aws.secretAccessKey", "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY");
        try {
            CONVERSE = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        CONVERSE.createContext("/model/", exchange -> {
            RECEIVED.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String content = ANSWERS.poll();
            String body = content == null
                    ? converse("end_turn", 10, 2, "[{\"text\":\"default\"}]") : content;
            byte[] out = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.getResponseHeaders().add("x-amzn-RequestId", "req-gw-tool-it");
            exchange.sendResponseHeaders(200, out.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(out);
            }
        });
        CONVERSE.start();
    }

    private static String converse(String stopReason, int in, int out, String contentJson) {
        return "{\"output\":{\"message\":{\"role\":\"assistant\",\"content\":" + contentJson + "}},"
                + "\"stopReason\":\"" + stopReason + "\",\"usage\":{\"inputTokens\":" + in + ",\"outputTokens\":" + out
                + ",\"totalTokens\":" + (in + out) + "},\"metrics\":{\"latencyMs\":5}}";
    }

    @Autowired
    private JdbcTemplate jdbc;

    @DynamicPropertySource
    static void bedrock(DynamicPropertyRegistry registry) {
        registry.add("gateway.bedrock.endpoint", () -> "http://127.0.0.1:" + CONVERSE.getAddress().getPort());
        registry.add("gateway.bedrock.connect-timeout", () -> "200ms");
        registry.add("gateway.bedrock.read-timeout", () -> "2s");
        registry.add("gateway.routing.models", () -> "bedrock-nova-micro");
        registry.add("gateway.egress.allowed-hosts", () -> "localhost,127.0.0.1");
    }

    @AfterAll
    static void stop() {
        CONVERSE.stop(0);
    }

    @BeforeEach
    void reset() {
        ANSWERS.clear();
        RECEIVED.clear();
    }

    private Reply step(String token, String run, Object body) {
        return post("/api/v1/chat", token,
                Map.of("Idempotency-Key", "step-" + UUID.randomUUID(), "X-Agent-Run-Id", run), body);
    }

    @Test
    @DisplayName("two-step loop through the gateway: TOOL_CALLS then STOP; ledger rows hold names and counts, never arguments or results")
    void toolLoop() throws Exception {
        String tenant = "tenant-bedrock-tools-" + UUID.randomUUID();
        String token = ToolCallingIT.agentToken(tenant, ToolCallingIT.CLIENT);
        String run = "run-" + UUID.randomUUID();
        List<Map<String, Object>> tools = ToolCallingIT.tools("searchLogs", "readRunbook");
        ANSWERS.add(converse("tool_use", 200, 20, "[{\"toolUse\":{\"toolUseId\":\"tu_1\",\"name\":\"searchLogs\","
                + "\"input\":{\"q\":\"" + SECRET_ARG + "\"}}}]"));
        ANSWERS.add(converse("end_turn", 260, 12, "[{\"text\":\"Likely an upstream timeout.\"}]"));

        List<Map<String, Object>> conversation = new ArrayList<>(List.of(
                Map.of("role", "SYSTEM", "content", "You are an SRE triage agent."),
                ToolCallingIT.user("Alert: HighErrorRate on payments-api")));

        Reply first = step(token, run, ToolCallingIT.stepBody(conversation, tools));
        assertEquals(200, first.status(), String.valueOf(first.body()));
        assertEquals("TOOL_CALLS", first.text("finishReason"));
        assertEquals("OK", first.text("status"));
        JsonNode calls = first.body().get("toolCalls");
        assertEquals("tu_1", calls.get(0).get("id").asText());
        assertEquals("searchLogs", calls.get(0).get("name").asText());
        assertEquals(SECRET_ARG, JSON.readTree(calls.get(0).get("arguments").asText()).get("q").asText());

        conversation.add(ToolCallingIT.assistantCalls(calls));
        conversation.add(ToolCallingIT.toolResult("tu_1", SECRET_RESULT));
        Reply last = step(token, run, ToolCallingIT.stepBody(conversation, tools));
        assertEquals(200, last.status(), String.valueOf(last.body()));
        assertEquals("STOP", last.text("finishReason"));
        assertEquals("Likely an upstream timeout.", last.text("output"));
        assertNull(last.body().get("toolCalls"));

        // The fake saw the tool config, then the toolUse and toolResult turns.
        assertEquals(2, RECEIVED.size());
        JsonNode firstWire = JSON.readTree(RECEIVED.get(0));
        assertEquals("searchLogs", firstWire.at("/toolConfig/tools/0/toolSpec/name").asText());
        JsonNode secondWire = JSON.readTree(RECEIVED.get(1));
        assertEquals("tu_1", secondWire.at("/messages/1/content/0/toolUse/toolUseId").asText());
        assertEquals(SECRET_RESULT, secondWire.at("/messages/2/content/0/toolResult/content/0/text").asText());

        List<Map<String, Object>> ledger = jdbc.queryForList("""
                SELECT agent_run_id, provider, model_key, tools_offered, tools_called, tool_calls_count, finish_reason,
                       status, input_tokens, output_tokens
                  FROM invocation_ledger WHERE tenant_id = ? ORDER BY created_at""", tenant);
        assertEquals(2, ledger.size());
        assertEquals("BEDROCK", ledger.get(0).get("provider"));
        assertEquals("bedrock-nova-micro", ledger.get(0).get("model_key"));
        assertEquals("readRunbook,searchLogs", ledger.get(0).get("tools_offered"));
        assertEquals("searchLogs", ledger.get(0).get("tools_called"));
        assertEquals(1, ((Number) ledger.get(0).get("tool_calls_count")).intValue());
        assertEquals("TOOL_CALLS", ledger.get(0).get("finish_reason"));
        assertEquals(200, ((Number) ledger.get(0).get("input_tokens")).intValue(), "provider-reported usage");
        assertEquals("STOP", ledger.get(1).get("finish_reason"));
        assertEquals(260, ((Number) ledger.get(1).get("input_tokens")).intValue());
        assertEquals(2, jdbc.queryForObject("SELECT steps FROM agent_run_usage WHERE tenant_id = ? AND agent_run_id = ?",
                Integer.class, tenant, run));

        String everything = jdbc.queryForList("SELECT t::text FROM invocation_ledger t WHERE tenant_id = ?",
                String.class, tenant).toString();
        assertFalse(everything.contains(SECRET_ARG), "no tool arguments in the ledger");
        assertFalse(everything.contains(SECRET_RESULT), "no tool results in the ledger");
    }

    @Test
    @DisplayName("a malformed toolUse from Bedrock is a PROVIDER_CONTRACT_FAILURE row, one request, no tool calls returned")
    void malformedToolUse() {
        String tenant = "tenant-bedrock-tools-bad-" + UUID.randomUUID();
        ANSWERS.add(converse("malformed_tool_use", 50, 5, "[{\"text\":\"calling\"}]"));
        Reply reply = step(ToolCallingIT.agentToken(tenant, ToolCallingIT.CLIENT), "run-" + UUID.randomUUID(),
                ToolCallingIT.stepBody(List.of(ToolCallingIT.user("go")), ToolCallingIT.tools("searchLogs")));

        assertEquals(502, reply.status(), String.valueOf(reply.body()));
        assertNull(reply.body().get("toolCalls"));
        assertEquals(1, RECEIVED.size(), "a contract failure is never re-sent");
        assertEquals("PROVIDER_CONTRACT_FAILURE", jdbc.queryForObject(
                "SELECT status FROM invocation_ledger WHERE tenant_id = ?", String.class, tenant));
    }

    @Test
    @DisplayName("a catalogue row without TOOL_CALLING: 422 TOOLS_NOT_SUPPORTED, nothing sent to Bedrock")
    void modelWithoutToolCapability() {
        String tenant = "tenant-bedrock-tools-422-" + UUID.randomUUID();
        jdbc.update("UPDATE model_descriptor SET capabilities = array_remove(capabilities, 'TOOL_CALLING') "
                + "WHERE model_key = 'bedrock-nova-micro'");
        try {
            Reply reply = step(ToolCallingIT.agentToken(tenant, ToolCallingIT.CLIENT), "run-" + UUID.randomUUID(),
                    ToolCallingIT.stepBody(List.of(ToolCallingIT.user("go")), ToolCallingIT.tools("searchLogs")));
            assertEquals(422, reply.status(), String.valueOf(reply.body()));
            assertEquals("TOOLS_NOT_SUPPORTED", reply.text("code"));
            assertEquals(0, RECEIVED.size());
        } finally {
            jdbc.update("UPDATE model_descriptor SET capabilities = array_append(capabilities, 'TOOL_CALLING') "
                    + "WHERE model_key = 'bedrock-nova-micro' AND NOT ('TOOL_CALLING' = ANY (capabilities))");
        }
    }
}

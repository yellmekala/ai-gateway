// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.provider.bedrock;

import com.explore.aigateway.core.invocation.CompletionResult;
import com.explore.aigateway.core.invocation.ExecutionCertainty;
import com.explore.aigateway.core.invocation.FinishReason;
import com.explore.aigateway.core.invocation.InvocationStatus;
import com.explore.aigateway.core.invocation.Message;
import com.explore.aigateway.core.invocation.MessageRole;
import com.explore.aigateway.core.invocation.NormalizedCompletionRequest;
import com.explore.aigateway.core.invocation.TaskClass;
import com.explore.aigateway.core.invocation.ToolCall;
import com.explore.aigateway.core.invocation.ToolDefinition;
import com.explore.aigateway.core.invocation.UsageSource;
import com.explore.aigateway.core.provider.Capability;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * GW-2 residual: the Bedrock tool path through the real AWS SDK client against a local fake of Converse (no AWS
 * account, no real credentials, no network). Wire shapes follow the Converse API reference ({@code toolConfig},
 * {@code toolUse}, {@code toolResult}, {@code stopReason}); like the other fixtures they were written from the
 * documentation, not recorded. {@code docs/runbooks/bedrock-tool-calling-live.md} is the pending real-AWS run that
 * confirms them.
 */
@DisplayName("Bedrock adapter: tool calling against a fake Converse endpoint (GW-2 residual)")
class BedrockToolCallingIT {

    private static final FakeBedrockServer SERVER = new FakeBedrockServer();
    private static final ObjectMapper JSON = new ObjectMapper();
    /** Test credentials, shaped like AWS's documented example pair. Not a real key. */
    private static final StaticCredentialsProvider FAKE_CREDENTIALS = StaticCredentialsProvider.create(
            AwsBasicCredentials.create("AKIAIOSFODNN7EXAMPLE", "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY"));
    private static final BedrockModelProvider PROVIDER = new BedrockModelProvider(
            new BedrockSettings("us-east-1", SERVER.endpoint(), Duration.ofMillis(200), Duration.ofSeconds(2)),
            FAKE_CREDENTIALS);

    private static final List<ToolDefinition> TOOLS = List.of(new ToolDefinition("searchLogs", "Search logs",
            "{\"type\":\"object\",\"properties\":{\"level\":{\"type\":\"string\"}}}"));

    @AfterAll
    static void stop() {
        SERVER.close();
    }

    @BeforeEach
    void reset() {
        SERVER.reset();
    }

    private static NormalizedCompletionRequest step(String modelKey, List<Message> messages) {
        return new NormalizedCompletionRequest(TaskClass.AGENT_TOOL_STEP, modelKey, "amazon.nova-micro-v1:0",
                null, null, null, messages, null, TOOLS);
    }

    private static List<Message> userOnly() {
        return List.of(new Message(MessageRole.USER, "go"));
    }

    private static FakeBedrockServer.Behaviour converse(String stopReason, int in, int out, String contentJson) {
        String body = "{\"output\":{\"message\":{\"role\":\"assistant\",\"content\":" + contentJson + "}},"
                + "\"stopReason\":\"" + stopReason + "\",\"usage\":{\"inputTokens\":" + in + ",\"outputTokens\":" + out
                + ",\"totalTokens\":" + (in + out) + "},\"metrics\":{\"latencyMs\":7}}";
        return new FakeBedrockServer.Behaviour(200, body, Map.of("x-amzn-RequestId", "req-tool-" + System.nanoTime()),
                0);
    }

    @Test
    @DisplayName("two-step loop: tool_use comes back as TOOL_CALLS; the caller's result goes back and a text answer ends it")
    void twoStepLoop() throws Exception {
        SERVER.enqueue(
                converse("tool_use", 120, 18, "[{\"text\":\"Checking.\"},{\"toolUse\":{\"toolUseId\":\"tu_1\","
                        + "\"name\":\"searchLogs\",\"input\":{\"level\":\"ERROR\"}}}]"),
                converse("end_turn", 150, 9, "[{\"text\":\"Cause: upstream timeout.\"}]"));

        List<Message> conversation = new ArrayList<>(List.of(
                new Message(MessageRole.SYSTEM, "You are a triage agent."),
                new Message(MessageRole.USER, "Alert: HighErrorRate")));

        CompletionResult first = PROVIDER.complete(step("bedrock-nova-micro", conversation));
        assertEquals(FinishReason.TOOL_CALLS, first.finishReason());
        assertEquals(ExecutionCertainty.EXECUTED, first.certainty());
        assertEquals(1, first.toolCalls().size());
        assertEquals("tu_1", first.toolCalls().get(0).id());
        assertEquals("searchLogs", first.toolCalls().get(0).name());
        assertEquals(JSON.readTree("{\"level\":\"ERROR\"}"), JSON.readTree(first.toolCalls().get(0).arguments()));
        assertEquals(120, first.usage().inputTokens());
        assertEquals(18, first.usage().outputTokens());
        assertEquals(UsageSource.PROVIDER_REPORTED, first.usage().source());

        // The caller runs the tool (never the gateway) and sends the result back.
        conversation.add(new Message(MessageRole.ASSISTANT, "", first.toolCalls(), null));
        conversation.add(new Message(MessageRole.TOOL, "3 ERROR lines", List.of(), "tu_1"));
        CompletionResult second = PROVIDER.complete(step("bedrock-nova-micro", conversation));
        assertEquals(FinishReason.STOP, second.finishReason());
        assertEquals("Cause: upstream timeout.", second.output());
        assertTrue(second.toolCalls().isEmpty());
        assertEquals(150, second.usage().inputTokens(), "usage accounted per step");

        assertEquals(2, SERVER.requestCount());
        JsonNode one = JSON.readTree(SERVER.requests().get(0).body());
        assertEquals("searchLogs", one.at("/toolConfig/tools/0/toolSpec/name").asText());
        assertEquals("object", one.at("/toolConfig/tools/0/toolSpec/inputSchema/json/type").asText());
        JsonNode two = JSON.readTree(SERVER.requests().get(1).body());
        assertEquals("searchLogs", two.at("/toolConfig/tools/0/toolSpec/name").asText());
        assertEquals(3, two.get("messages").size(), "user, assistant(toolUse), user(toolResult)");
        assertEquals("tu_1", two.at("/messages/1/content/0/toolUse/toolUseId").asText());
        assertEquals("ERROR", two.at("/messages/1/content/0/toolUse/input/level").asText());
        assertEquals("user", two.at("/messages/2/role").asText());
        assertEquals("tu_1", two.at("/messages/2/content/0/toolResult/toolUseId").asText());
        assertEquals("3 ERROR lines", two.at("/messages/2/content/0/toolResult/content/0/text").asText());
    }

    @Test
    @DisplayName("two tool uses in one answer come back in order, ids intact")
    void parallelToolUse() {
        SERVER.always(converse("tool_use", 10, 4, "[{\"toolUse\":{\"toolUseId\":\"a\",\"name\":\"searchLogs\","
                + "\"input\":{}}},{\"toolUse\":{\"toolUseId\":\"b\",\"name\":\"searchLogs\","
                + "\"input\":{\"level\":\"WARN\"}}}]"));
        CompletionResult r = PROVIDER.complete(step("bedrock-nova-micro", userOnly()));
        assertEquals(List.of("a", "b"), r.toolCalls().stream().map(ToolCall::id).toList());
        assertEquals("{}", r.toolCalls().get(0).arguments());
    }

    @Test
    @DisplayName("malformed tool use (stopReason malformed_tool_use) is a contract failure, sent once, never retried")
    void malformedToolUse() {
        SERVER.always(converse("malformed_tool_use", 10, 4, "[{\"text\":\"I will call\"}]"));
        RuntimeException e = assertThrows(RuntimeException.class,
                () -> PROVIDER.complete(step("bedrock-nova-micro", userOnly())));
        assertEquals(InvocationStatus.PROVIDER_CONTRACT_FAILURE,
                PROVIDER.classify(e, ExecutionCertainty.UNKNOWN).status());
        assertEquals(1, SERVER.requestCount());
    }

    @Test
    @DisplayName("a tool_use stop with no toolUse block, and a toolUse block without a name, are contract failures")
    void incompleteToolUse() {
        SERVER.always(converse("tool_use", 10, 4, "[{\"text\":\"nothing to call\"}]"));
        assertThrows(BedrockResponseException.class, () -> PROVIDER.complete(step("bedrock-nova-micro", userOnly())));
        SERVER.always(converse("tool_use", 10, 4, "[{\"toolUse\":{\"toolUseId\":\"t\",\"input\":{}}}]"));
        RuntimeException e = assertThrows(RuntimeException.class,
                () -> PROVIDER.complete(step("bedrock-nova-micro", userOnly())));
        assertEquals(InvocationStatus.PROVIDER_CONTRACT_FAILURE,
                PROVIDER.classify(e, ExecutionCertainty.UNKNOWN).status());
    }

    @Test
    @DisplayName("provider errors on a tool step keep the existing mapping, one request, no SDK retry")
    void errorMapping() {
        SERVER.always(FakeBedrockServer.error(429, "ThrottlingException", "Too many requests"));
        RuntimeException e = assertThrows(RuntimeException.class,
                () -> PROVIDER.complete(step("bedrock-nova-micro", userOnly())));
        assertEquals(InvocationStatus.RETRYABLE_FAILURE,
                PROVIDER.classify(e, ExecutionCertainty.UNKNOWN).status());
        assertEquals(1, SERVER.requestCount());
    }

    @Test
    @DisplayName("only tool-capable Bedrock models advertise TOOL_CALLING; a tool step to any other model sends nothing")
    void capabilityGate() {
        assertTrue(PROVIDER.capabilities("bedrock-nova-micro").contains(Capability.TOOL_CALLING));
        assertEquals(Set.of(Capability.CHAT), PROVIDER.capabilities("bedrock-some-other-model"));
        assertFalse(PROVIDER.capabilities("bedrock-some-other-model").contains(Capability.TOOL_CALLING));

        assertThrows(BedrockRequestNotExpressibleException.class,
                () -> PROVIDER.complete(step("bedrock-some-other-model", userOnly())));
        assertEquals(0, SERVER.requestCount(), "refused before sending");
    }
}

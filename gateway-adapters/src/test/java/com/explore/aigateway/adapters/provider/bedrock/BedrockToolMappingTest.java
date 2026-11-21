// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.provider.bedrock;

import com.explore.aigateway.core.invocation.CompletionResult;
import com.explore.aigateway.core.invocation.FinishReason;
import com.explore.aigateway.core.invocation.Message;
import com.explore.aigateway.core.invocation.MessageRole;
import com.explore.aigateway.core.invocation.NormalizedCompletionRequest;
import com.explore.aigateway.core.invocation.TaskClass;
import com.explore.aigateway.core.invocation.ToolCall;
import com.explore.aigateway.core.invocation.ToolDefinition;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.document.Document;
import software.amazon.awssdk.services.bedrockruntime.model.ContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ConversationRole;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseOutput;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseRequest;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseResponse;
import software.amazon.awssdk.services.bedrockruntime.model.StopReason;
import software.amazon.awssdk.services.bedrockruntime.model.TokenUsage;
import software.amazon.awssdk.services.bedrockruntime.model.ToolUseBlock;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * D1.3.1: the Bedrock adapter's Converse mapping for tools ({@code toolConfig}), tool calls ({@code toolUse}) and
 * tool results ({@code toolResult}). Unit tests on SDK model objects only: no Bedrock call, no credentials.
 */
@DisplayName("Bedrock adapter maps tools via Converse toolConfig, toolUse and toolResult (D1.3.1)")
class BedrockToolMappingTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static NormalizedCompletionRequest toolStep(List<Message> messages) {
        return new NormalizedCompletionRequest(TaskClass.AGENT_TOOL_STEP, "bedrock-nova-micro",
                "amazon.nova-micro-v1:0", null, null, null, messages, null,
                List.of(new ToolDefinition("searchLogs", "Search structured logs",
                        "{\"type\":\"object\",\"properties\":{\"level\":{\"type\":\"string\"},\"minutes\":{\"type\":\"integer\"}}}")));
    }

    @Test
    @DisplayName("request: toolConfig carries the schema; tool calls become toolUse; consecutive results share one user turn")
    void requestMapping() throws Exception {
        ConverseRequest req = BedrockModelProvider.toProvider(toolStep(List.of(
                new Message(MessageRole.SYSTEM, "You are a triage agent."),
                new Message(MessageRole.USER, "Alert: HighErrorRate"),
                new Message(MessageRole.ASSISTANT, "", List.of(
                        new ToolCall("tu_1", "searchLogs", "{\"level\":\"ERROR\",\"minutes\":15}"),
                        new ToolCall("tu_2", "searchLogs", "{\"level\":\"WARN\"}")), null),
                new Message(MessageRole.TOOL, "3 lines", List.of(), "tu_1"),
                new Message(MessageRole.TOOL, "0 lines", List.of(), "tu_2"))));

        var spec = req.toolConfig().tools().get(0).toolSpec();
        assertEquals("searchLogs", spec.name());
        assertEquals("Search structured logs", spec.description());
        assertEquals(JSON.readTree("{\"type\":\"object\",\"properties\":{\"level\":{\"type\":\"string\"},"
                + "\"minutes\":{\"type\":\"integer\"}}}"), JSON.readTree(BedrockDocuments.toJson(spec.inputSchema().json())));

        assertEquals(3, req.messages().size(), "user, assistant(toolUse x2), user(toolResult x2)");
        var assistant = req.messages().get(1);
        assertEquals(ConversationRole.ASSISTANT, assistant.role());
        assertEquals(2, assistant.content().size(), "no empty text block, two toolUse blocks");
        assertEquals("tu_1", assistant.content().get(0).toolUse().toolUseId());
        assertEquals(15, assistant.content().get(0).toolUse().input().asMap().get("minutes").asNumber().intValue());

        var results = req.messages().get(2);
        assertEquals(ConversationRole.USER, results.role());
        assertEquals(2, results.content().size());
        assertEquals("tu_1", results.content().get(0).toolResult().toolUseId());
        assertEquals("3 lines", results.content().get(0).toolResult().content().get(0).text());
        assertEquals("tu_2", results.content().get(1).toolResult().toolUseId());
    }

    @Test
    @DisplayName("a request without tools sends no toolConfig, as before")
    void noToolsNoConfig() {
        ConverseRequest req = BedrockModelProvider.toProvider(new NormalizedCompletionRequest(TaskClass.SUMMARY,
                "bedrock-nova-micro", "amazon.nova-micro-v1:0", null, null, null,
                List.of(new Message(MessageRole.USER, "hi")), null));
        assertNull(req.toolConfig());
    }

    @Test
    @DisplayName("response: a tool_use stop comes back as TOOL_CALLS with the calls and their JSON input")
    void responseMapping() throws Exception {
        ConverseResponse response = ConverseResponse.builder()
                .stopReason(StopReason.TOOL_USE)
                .usage(TokenUsage.builder().inputTokens(120).outputTokens(18).totalTokens(138).build())
                .output(ConverseOutput.fromMessage(software.amazon.awssdk.services.bedrockruntime.model.Message.builder()
                        .role(ConversationRole.ASSISTANT)
                        .content(ContentBlock.fromText("Checking the logs."),
                                ContentBlock.fromToolUse(ToolUseBlock.builder().toolUseId("tu_9").name("searchLogs")
                                        .input(Document.fromMap(Map.of("level", Document.fromString("ERROR"))))
                                        .build()))
                        .build()))
                .build();

        CompletionResult result = BedrockModelProvider.fromProvider(response, true);
        assertThrows(BedrockResponseException.class, () -> BedrockModelProvider.fromProvider(response),
                "the same answer to a call that offered no tools is a contract failure");

        assertEquals(FinishReason.TOOL_CALLS, result.finishReason());
        assertEquals("Checking the logs.", result.output());
        assertEquals(1, result.toolCalls().size());
        assertEquals("tu_9", result.toolCalls().get(0).id());
        assertEquals("searchLogs", result.toolCalls().get(0).name());
        assertEquals(JSON.readTree("{\"level\":\"ERROR\"}"), JSON.readTree(result.toolCalls().get(0).arguments()));
        assertEquals(120, result.usage().inputTokens());
    }

    @Test
    @DisplayName("response: a malformed tool use, or a tool_use stop with no toolUse block, is a contract failure")
    void malformed() {
        var message = software.amazon.awssdk.services.bedrockruntime.model.Message.builder()
                .role(ConversationRole.ASSISTANT).content(ContentBlock.fromText("x")).build();
        assertThrows(BedrockResponseException.class, () -> BedrockModelProvider.fromProvider(ConverseResponse.builder()
                .stopReason(StopReason.MALFORMED_TOOL_USE).output(ConverseOutput.fromMessage(message)).build(), true));
        assertThrows(BedrockResponseException.class, () -> BedrockModelProvider.fromProvider(ConverseResponse.builder()
                .stopReason(StopReason.TOOL_USE).output(ConverseOutput.fromMessage(message)).build(), true));
    }

    @Test
    @DisplayName("a tool argument that is not JSON is refused before sending")
    void argumentsMustBeJson() {
        assertThrows(BedrockRequestNotExpressibleException.class, () -> BedrockModelProvider.toProvider(toolStep(List.of(
                new Message(MessageRole.USER, "go"),
                new Message(MessageRole.ASSISTANT, "", List.of(new ToolCall("tu_1", "searchLogs", "not json")), null),
                new Message(MessageRole.TOOL, "r", List.of(), "tu_1")))));
    }
}

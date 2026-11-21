// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.provider.openai;

import com.explore.aigateway.core.invocation.CompletionResult;
import com.explore.aigateway.core.invocation.FinishReason;
import com.explore.aigateway.core.invocation.Message;
import com.explore.aigateway.core.invocation.MessageRole;
import com.explore.aigateway.core.invocation.NormalizedCompletionRequest;
import com.explore.aigateway.core.invocation.TaskClass;
import com.explore.aigateway.core.invocation.ToolCall;
import com.explore.aigateway.core.invocation.ToolDefinition;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.openai.api.OpenAiApi.ChatCompletion;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * D1.3.1: the OpenAI adapter's translation of tools, tool calls and tool results, both ways. Pure mapping on recorded
 * shapes; no network and no key.
 */
@DisplayName("OpenAI adapter maps tools and tool calls both ways (D1.3.1)")
class OpenAiToolMappingTest {

    private static final ObjectMapper JSON = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private static NormalizedCompletionRequest toolStep() {
        return new NormalizedCompletionRequest(TaskClass.AGENT_TOOL_STEP, "openai-gpt-4o-mini", "gpt-4o-mini",
                null, null, null, List.of(
                new Message(MessageRole.SYSTEM, "You are a triage agent."),
                new Message(MessageRole.USER, "Alert: HighErrorRate"),
                new Message(MessageRole.ASSISTANT, "", List.of(
                        new ToolCall("call_1", "queryPrometheus", "{\"query\":\"up\"}")), null),
                new Message(MessageRole.TOOL, "{\"series\":[]}", List.of(), "call_1")),
                null, List.of(new ToolDefinition("queryPrometheus", "Run a read-only PromQL query",
                "{\"type\":\"object\",\"properties\":{\"query\":{\"type\":\"string\"}},\"required\":[\"query\"]}")));
    }

    @Test
    @DisplayName("request: tools become function tools; the assistant turn carries tool_calls; the TOOL turn a tool_call_id")
    void requestMapping() throws Exception {
        JsonNode body = JSON.valueToTree(OpenAiModelProvider.toProvider(toolStep()));

        JsonNode tool = body.get("tools").get(0);
        assertEquals("function", tool.get("type").asText());
        assertEquals("queryPrometheus", tool.get("function").get("name").asText());
        assertEquals("object", tool.get("function").get("parameters").get("type").asText());
        assertEquals("string", tool.get("function").get("parameters").get("properties").get("query").get("type").asText());

        JsonNode assistant = body.get("messages").get(2);
        assertEquals("assistant", assistant.get("role").asText());
        assertTrue(assistant.get("content") == null || assistant.get("content").isNull(),
                "an assistant turn with only tool calls sends no content");
        assertEquals("call_1", assistant.get("tool_calls").get(0).get("id").asText());
        assertEquals("function", assistant.get("tool_calls").get(0).get("type").asText());
        assertEquals("queryPrometheus", assistant.get("tool_calls").get(0).get("function").get("name").asText());
        assertEquals("{\"query\":\"up\"}", assistant.get("tool_calls").get(0).get("function").get("arguments").asText());

        JsonNode result = body.get("messages").get(3);
        assertEquals("tool", result.get("role").asText());
        assertEquals("call_1", result.get("tool_call_id").asText());
        assertEquals("{\"series\":[]}", result.get("content").asText());
        assertFalse(body.get("store").asBoolean(), "still store=false");
    }

    @Test
    @DisplayName("a request without tools sends no tools field, as before")
    void noToolsNoField() {
        NormalizedCompletionRequest plain = new NormalizedCompletionRequest(TaskClass.SUMMARY, "m", "gpt-4o-mini",
                null, null, null, List.of(new Message(MessageRole.USER, "hi")), null);
        JsonNode body = JSON.valueToTree(OpenAiModelProvider.toProvider(plain));
        assertTrue(body.get("tools") == null || body.get("tools").isNull());
    }

    @Test
    @DisplayName("response: tool_calls with null content come back as TOOL_CALLS with the calls")
    void responseMapping() throws Exception {
        ChatCompletion completion = JSON.readValue("""
                {"id":"chatcmpl-1","object":"chat.completion","created":1,"model":"gpt-4o-mini",
                 "choices":[{"index":0,"finish_reason":"tool_calls","message":{"role":"assistant","content":null,
                   "tool_calls":[{"id":"call_2","type":"function",
                                  "function":{"name":"searchLogs","arguments":"{\\"service\\":\\"payments-api\\"}"}}]}}],
                 "usage":{"prompt_tokens":812,"completion_tokens":41,"total_tokens":853}}
                """, ChatCompletion.class);

        CompletionResult result = OpenAiModelProvider.fromProvider(completion, true);
        assertThrows(ProviderResponseException.class, () -> OpenAiModelProvider.fromProvider(completion),
                "the same answer to a call that offered no tools is a contract failure");

        assertEquals(FinishReason.TOOL_CALLS, result.finishReason());
        assertEquals("", result.output());
        assertEquals(List.of(new ToolCall("call_2", "searchLogs", "{\"service\":\"payments-api\"}")),
                result.toolCalls());
        assertEquals(812, result.usage().inputTokens());
    }

    @Test
    @DisplayName("response: a tool_calls finish with no calls is a contract failure, not an empty answer")
    void toolFinishWithoutCalls() throws Exception {
        ChatCompletion completion = JSON.readValue("""
                {"id":"chatcmpl-2","choices":[{"index":0,"finish_reason":"tool_calls",
                  "message":{"role":"assistant","content":"x"}}]}
                """, ChatCompletion.class);
        assertThrows(ProviderResponseException.class, () -> OpenAiModelProvider.fromProvider(completion, true));
    }
}

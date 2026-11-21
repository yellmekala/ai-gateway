// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.invocation;

import com.explore.aigateway.core.ledger.ToolActivity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("Tool-calling contracts in core (D1.3.1)")
class ToolCallingContractTest {

    private static final String SECRET = "argument-secret-4111";

    @Test
    @DisplayName("toString never carries tool arguments, tool results, schemas or descriptions")
    void toStringIsRedacted() {
        ToolCall call = new ToolCall("call_1", "queryPrometheus", "{\"q\":\"" + SECRET + "\"}");
        Message assistant = new Message(MessageRole.ASSISTANT, "", List.of(call), null);
        Message result = new Message(MessageRole.TOOL, "result " + SECRET, List.of(), "call_1");
        ToolDefinition tool = new ToolDefinition("queryPrometheus", "desc " + SECRET,
                "{\"type\":\"object\",\"description\":\"" + SECRET + "\"}");
        NormalizedCompletionRequest request = new NormalizedCompletionRequest(TaskClass.AGENT_TOOL_STEP, "m", "m",
                null, null, null, List.of(new Message(MessageRole.USER, "hi"), assistant, result), null,
                List.of(tool));
        CompletionResult answer = new CompletionResult("", FinishReason.TOOL_CALLS, null, "ref",
                ExecutionCertainty.EXECUTED, List.of(call));

        for (Object o : List.of(call, assistant, result, tool, request, answer)) {
            assertFalse(o.toString().contains(SECRET), o.getClass().getSimpleName() + " leaks: " + o);
        }
        assertTrue(call.toString().contains("queryPrometheus"), "the name is an identifier and may be shown");
    }

    @Test
    @DisplayName("a turn's tool fields are allowed only on the right role")
    void roleRules() {
        ToolCall call = new ToolCall("c", "t", "{}");
        assertThrows(IllegalArgumentException.class, () -> new Message(MessageRole.USER, "x", List.of(call), null));
        assertThrows(IllegalArgumentException.class, () -> new Message(MessageRole.TOOL, "x", List.of(), null));
        assertThrows(IllegalArgumentException.class, () -> new Message(MessageRole.USER, "x", List.of(), "c"));
        Message tool = new Message(MessageRole.TOOL, "x", List.of(), "c");
        assertEquals("c", tool.withContent("[CARD]").toolCallId(), "masking keeps the tool call id");
    }

    @Test
    @DisplayName("TOOL_CALLS and tool calls come together or not at all")
    void finishReasonAndCallsAgree() {
        assertThrows(IllegalArgumentException.class, () -> new CompletionResult("", FinishReason.TOOL_CALLS, null,
                "r", ExecutionCertainty.EXECUTED, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new CompletionResult("x", FinishReason.STOP, null,
                "r", ExecutionCertainty.EXECUTED, List.of(new ToolCall("c", "t", "{}"))));
    }

    @Test
    @DisplayName("fingerprints: unchanged for a plain call, different when tools or tool fields differ")
    void fingerprints() {
        List<Message> plain = List.of(new Message(MessageRole.USER, "hi"));
        assertEquals(RequestFingerprint.of(TaskClass.SUMMARY, plain, null),
                RequestFingerprint.of(TaskClass.SUMMARY, plain, null, List.of()), "no tools, same fingerprint as before");

        List<ToolDefinition> a = List.of(new ToolDefinition("a", "", "{\"type\":\"object\"}"));
        List<ToolDefinition> b = List.of(new ToolDefinition("b", "", "{\"type\":\"object\"}"));
        assertNotEquals(RequestFingerprint.of(TaskClass.AGENT_TOOL_STEP, plain, null, a),
                RequestFingerprint.of(TaskClass.AGENT_TOOL_STEP, plain, null, b));

        List<Message> r1 = List.of(new Message(MessageRole.USER, "hi"),
                new Message(MessageRole.ASSISTANT, "", List.of(new ToolCall("c1", "a", "{}")), null),
                new Message(MessageRole.TOOL, "x", List.of(), "c1"));
        List<Message> r2 = List.of(new Message(MessageRole.USER, "hi"),
                new Message(MessageRole.ASSISTANT, "", List.of(new ToolCall("c1", "a", "{\"k\":1}")), null),
                new Message(MessageRole.TOOL, "x", List.of(), "c1"));
        assertNotEquals(RequestFingerprint.of(TaskClass.AGENT_TOOL_STEP, r1, null, a),
                RequestFingerprint.of(TaskClass.AGENT_TOOL_STEP, r2, null, a), "arguments are part of the request");
    }

    @Test
    @DisplayName("the ledger's tool activity accepts identifiers only, sorted and distinct, with the call count kept")
    void toolActivityIsIdentifiersOnly() {
        ToolActivity activity = ToolActivity.offered("run-00000001", List.of("searchLogs", "queryPrometheus"))
                .withCalls(List.of("searchLogs", "searchLogs"));
        assertEquals(List.of("queryPrometheus", "searchLogs"), activity.offered());
        assertEquals(List.of("searchLogs"), activity.called());
        assertEquals(2, activity.callCount());
        assertEquals("queryPrometheus,searchLogs", ToolActivity.joined(activity.offered()));
        assertThrows(IllegalArgumentException.class, () -> ToolActivity.offered("run-00000001",
                List.of("rate(http_requests_total[5m])")));
        assertThrows(IllegalArgumentException.class, () -> ToolActivity.offered("bad run id", List.of()));
    }
}

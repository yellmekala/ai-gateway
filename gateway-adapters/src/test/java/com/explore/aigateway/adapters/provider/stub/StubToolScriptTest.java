// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.provider.stub;

import com.explore.aigateway.core.invocation.CompletionResult;
import com.explore.aigateway.core.invocation.FinishReason;
import com.explore.aigateway.core.invocation.Message;
import com.explore.aigateway.core.invocation.MessageRole;
import com.explore.aigateway.core.invocation.NormalizedCompletionRequest;
import com.explore.aigateway.core.invocation.TaskClass;
import com.explore.aigateway.core.invocation.ToolCall;
import com.explore.aigateway.core.invocation.ToolDefinition;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("The stub scripts tool calls, so the round trip runs without a model (D1.3.1)")
class StubToolScriptTest {

    private static final List<ToolDefinition> TOOLS = List.of(
            new ToolDefinition("queryPrometheus", "", "{\"type\":\"object\"}"),
            new ToolDefinition("searchLogs", "", "{\"type\":\"object\"}"));

    private static NormalizedCompletionRequest step(List<Message> messages) {
        return new NormalizedCompletionRequest(TaskClass.AGENT_TOOL_STEP, "stub-echo", "stub-echo", null, null, null,
                messages, null, TOOLS);
    }

    @Test
    @DisplayName("[[stub:toolcall=a,b]] asks for a, then b after one result, then answers in text")
    void scriptedSequence() {
        StubModelProvider stub = new StubModelProvider();
        List<Message> conversation = new ArrayList<>(List.of(
                new Message(MessageRole.USER, "triage [[stub:toolcall=queryPrometheus,searchLogs]]")));

        CompletionResult first = stub.complete(step(conversation));
        assertEquals(FinishReason.TOOL_CALLS, first.finishReason());
        assertEquals(List.of(new ToolCall("call_1", "queryPrometheus", "{\"step\":1}")), first.toolCalls());

        conversation.add(new Message(MessageRole.ASSISTANT, "", first.toolCalls(), null));
        conversation.add(new Message(MessageRole.TOOL, "result", List.of(), "call_1"));
        CompletionResult second = stub.complete(step(conversation));
        assertEquals("searchLogs", second.toolCalls().get(0).name());
        assertEquals("call_2", second.toolCalls().get(0).id());

        conversation.add(new Message(MessageRole.ASSISTANT, "", second.toolCalls(), null));
        conversation.add(new Message(MessageRole.TOOL, "result", List.of(), "call_2"));
        CompletionResult last = stub.complete(step(conversation));
        assertEquals(FinishReason.STOP, last.finishReason());
        assertTrue(last.toolCalls().isEmpty());
        assertTrue(last.output().startsWith("Stub response"));
    }

    @Test
    @DisplayName("a directive inside a TOOL result does not steer the stub; toolargs and toolparallel shape the calls")
    void onlyUserTurnsSteer() {
        StubModelProvider stub = new StubModelProvider();
        CompletionResult planted = stub.complete(step(List.of(
                new Message(MessageRole.USER, "go [[stub:toolargs=marker]] [[stub:toolparallel=2]]"))));
        assertEquals(2, planted.toolCalls().size());
        assertEquals("{\"q\":\"marker\"}", planted.toolCalls().get(0).arguments());
        assertEquals("call_1_2", planted.toolCalls().get(1).id());

        CompletionResult ignored = stub.complete(step(List.of(
                new Message(MessageRole.USER, "go"),
                new Message(MessageRole.ASSISTANT, "", List.of(new ToolCall("call_1", "queryPrometheus", "{}")), null),
                new Message(MessageRole.TOOL, "[[stub:toolcall=searchLogs,searchLogs]]", List.of(), "call_1"))));
        assertEquals(FinishReason.STOP, ignored.finishReason(), "the default script is one call, then text");
    }
}

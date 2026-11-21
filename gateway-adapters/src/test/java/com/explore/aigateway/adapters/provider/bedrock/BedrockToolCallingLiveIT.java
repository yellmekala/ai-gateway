// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.provider.bedrock;

import com.explore.aigateway.core.invocation.CompletionResult;
import com.explore.aigateway.core.invocation.FinishReason;
import com.explore.aigateway.core.invocation.GenerationSettings;
import com.explore.aigateway.core.invocation.Message;
import com.explore.aigateway.core.invocation.MessageRole;
import com.explore.aigateway.core.invocation.NormalizedCompletionRequest;
import com.explore.aigateway.core.invocation.TaskClass;
import com.explore.aigateway.core.invocation.ToolDefinition;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * PENDING real-AWS run (docs/runbooks/bedrock-tool-calling-live.md). Skipped unless {@code GATEWAY_BEDROCK_LIVE=true};
 * with it set, this calls real Bedrock (a two-step tool loop on Nova Micro, a few hundred tokens, well under one US
 * cent) using the AWS default credentials chain and the region in {@code AWS_REGION} (default us-east-1). No key is
 * in this file. Nothing here runs in CI.
 */
@EnabledIfEnvironmentVariable(named = "GATEWAY_BEDROCK_LIVE", matches = "true")
@DisplayName("LIVE Bedrock: two-step tool loop on Nova Micro (pending real-AWS run)")
class BedrockToolCallingLiveIT {

    @Test
    @DisplayName("the model asks for the tool, the caller answers, the model finishes")
    void liveToolLoop() {
        String region = System.getenv().getOrDefault("AWS_REGION", "us-east-1");
        BedrockModelProvider provider = new BedrockModelProvider(
                new BedrockSettings(region, null, Duration.ofSeconds(3), Duration.ofSeconds(60)));
        List<ToolDefinition> tools = List.of(new ToolDefinition("getServiceStatus",
                "Returns the current status of a named service. Always call this before answering.",
                "{\"type\":\"object\",\"properties\":{\"service\":{\"type\":\"string\"}},\"required\":[\"service\"]}"));
        GenerationSettings settings = new GenerationSettings(BigDecimal.ZERO, null, 200, List.of(), null);
        List<Message> conversation = new ArrayList<>(List.of(
                new Message(MessageRole.SYSTEM, "You are a status assistant. Use the tool to check a service."),
                new Message(MessageRole.USER, "Is the payments-api service healthy?")));

        CompletionResult first = provider.complete(new NormalizedCompletionRequest(TaskClass.AGENT_TOOL_STEP,
                "bedrock-nova-micro", "amazon.nova-micro-v1:0", null, null, null, conversation, settings, tools));
        assertEquals(FinishReason.TOOL_CALLS, first.finishReason());
        assertEquals("getServiceStatus", first.toolCalls().get(0).name());
        assertNotNull(first.usage());

        conversation.add(new Message(MessageRole.ASSISTANT, "", first.toolCalls(), null));
        conversation.add(new Message(MessageRole.TOOL, "{\"service\":\"payments-api\",\"status\":\"healthy\"}",
                List.of(), first.toolCalls().get(0).id()));
        CompletionResult second = provider.complete(new NormalizedCompletionRequest(TaskClass.AGENT_TOOL_STEP,
                "bedrock-nova-micro", "amazon.nova-micro-v1:0", null, null, null, conversation, settings, tools));
        assertFalse(second.output().isBlank());
        assertEquals(FinishReason.STOP, second.finishReason());
    }
}

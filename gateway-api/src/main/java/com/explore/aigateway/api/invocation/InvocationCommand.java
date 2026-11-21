// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.invocation;

import com.explore.aigateway.core.invocation.GenerationSettings;
import com.explore.aigateway.core.invocation.Message;
import com.explore.aigateway.core.invocation.TaskClass;
import com.explore.aigateway.core.invocation.ToolDefinition;

import java.util.List;
import java.util.Map;

/**
 * What the controller hands the service after validation. No tenant: that comes from the token.
 * <p>
 * Exactly one of {@code messages} or {@code prompt} is set. A prompt call names a registered prompt
 * and supplies variables; the messages and settings then come from the tenant's active version, so
 * the ledger can say which reviewed prompt was paid for.
 * <p>
 * D1.3.1 (ADR-24): {@code tools} are the tools an agent step offers (messages shape only, already validated), and
 * {@code agentRunId} the caller's {@code X-Agent-Run-Id}, which groups steps for the run limits and the ledger.
 * Both are empty or null for every other call.
 */
public record InvocationCommand(TaskClass taskClass, List<Message> messages, GenerationSettings settings,
                                PromptCall prompt, List<ToolDefinition> tools, String agentRunId) {

    /**
     * {@code pinnedVersion} and {@code evaluation} are set only by the evaluation runner, never from a request
     * body: a chat caller always gets the tenant's active version. An evaluation call renders the named
     * candidate version and bypasses the response caches, because a cached answer is not a measurement.
     */
    public record PromptCall(String promptId, Map<String, String> variables, Integer pinnedVersion,
                             boolean evaluation) {

        public PromptCall {
            variables = variables == null ? Map.of() : Map.copyOf(variables);
        }

        public PromptCall(String promptId, Map<String, String> variables) {
            this(promptId, variables, null, false);
        }

        @Override
        public String toString() {
            return "PromptCall[promptId=" + promptId + ", variables=" + variables.keySet() + "]";
        }
    }

    public InvocationCommand {
        if ((messages == null || messages.isEmpty()) == (prompt == null)) {
            throw new IllegalArgumentException("exactly one of messages or prompt is required");
        }
        messages = messages == null ? List.of() : List.copyOf(messages);
        tools = tools == null ? List.of() : List.copyOf(tools);
        if (!tools.isEmpty() && prompt != null) {
            throw new IllegalArgumentException("tools are offered with messages only");
        }
    }

    public InvocationCommand(TaskClass taskClass, List<Message> messages, GenerationSettings settings,
                             PromptCall prompt) {
        this(taskClass, messages, settings, prompt, List.of(), null);
    }

    public InvocationCommand(TaskClass taskClass, List<Message> messages, GenerationSettings settings) {
        this(taskClass, messages, settings, null);
    }

    public static InvocationCommand forPrompt(TaskClass taskClass, String promptId, Map<String, String> variables) {
        return new InvocationCommand(taskClass, null, null, new PromptCall(promptId, variables));
    }

    public static InvocationCommand forEvaluation(TaskClass taskClass, String promptId, int version,
                                                  Map<String, String> variables) {
        return new InvocationCommand(taskClass, null, null, new PromptCall(promptId, variables, version, true));
    }

    /** The same call, grouped under an agent run (the caller's {@code X-Agent-Run-Id}). */
    public InvocationCommand inRun(String runId) {
        return new InvocationCommand(taskClass, prompt == null ? messages : null, settings, prompt, tools, runId);
    }

    public boolean offersTools() {
        return !tools.isEmpty();
    }

    public List<String> toolNames() {
        return tools.stream().map(ToolDefinition::name).toList();
    }

    @Override
    public String toString() {
        return "InvocationCommand[taskClass=" + taskClass + ", messages=" + messages.size() + " redacted, prompt="
                + prompt + ", tools=" + toolNames() + ", agentRunId=" + agentRunId + "]";
    }
}

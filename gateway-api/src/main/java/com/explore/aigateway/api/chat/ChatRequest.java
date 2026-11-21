// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.chat;

import com.explore.aigateway.api.invocation.InvocationCommand;
import com.explore.aigateway.core.invocation.GenerationSettings;
import com.explore.aigateway.core.invocation.Message;
import com.explore.aigateway.core.invocation.MessageRole;
import com.explore.aigateway.core.invocation.TaskClass;
import com.explore.aigateway.core.invocation.ToolCall;
import com.explore.aigateway.core.invocation.ToolDefinition;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * Request body for {@code POST /api/v1/chat}.
 * <p>
 * There is no tenant field and no model field. Tenant comes from the token; the model is the
 * gateway's routing decision (ADR-6). Unknown JSON properties are rejected globally, so a caller who
 * adds {@code "tenantId"} gets a 400 instead of a false sense that it was honoured.
 * <p>
 * Two shapes, exactly one per request: raw {@code messages} (with optional {@code settings}), or a
 * registered {@code prompt} with variables. A prompt call takes its settings from the prompt
 * version, so a caller cannot quietly change what was reviewed by sending a different temperature.
 * <p>
 * D1.3.1 (ADR-24, {@code contracts/gateway/tool-calling.v1.md}): an {@code AGENT_TOOL_STEP} request adds
 * {@code tools}, and its messages may carry {@code toolCalls} (ASSISTANT) and {@code toolCallId} (TOOL). The tool
 * rules are checked by {@link ToolRequestValidator} so they answer {@code INVALID_TOOLS}, not the generic code.
 */
public record ChatRequest(@NotNull TaskClass taskClass,
                          @Size(min = 1, max = 50) List<@Valid ChatMessage> messages,
                          @Valid Settings settings,
                          @Valid PromptInput prompt,
                          List<ToolSpec> tools) {

    /** The shape before tool calling: no tools. */
    public ChatRequest(TaskClass taskClass, List<ChatMessage> messages, Settings settings, PromptInput prompt) {
        this(taskClass, messages, settings, prompt, null);
    }

    public record PromptInput(@NotBlank @Size(max = 128) String promptId,
                              @Size(max = 32) Map<@NotBlank @Size(max = 64) String, @NotNull @Size(max = 32_000) String> variables) {

        @Override
        public String toString() {
            return "PromptInput[promptId=" + promptId + ", variables=<redacted>]";
        }
    }

    /**
     * A tool the caller offers for this step. {@code parameters} is a JSON Schema object, forwarded to the provider;
     * the gateway never runs the tool. Size and shape rules are in {@link ToolRequestValidator}.
     */
    public record ToolSpec(String name, String description, JsonNode parameters) {

        @Override
        public String toString() {
            return "ToolSpec[name=" + name + ", description=<redacted>, parameters=<redacted>]";
        }
    }

    /** A tool call the model asked for in an earlier step, replayed in an ASSISTANT turn. Arguments are JSON text. */
    public record ToolCallInput(String id, String name, String arguments) {

        ToolCall toToolCall() {
            return new ToolCall(id, name, arguments);
        }

        @Override
        public String toString() {
            return "ToolCallInput[id=" + id + ", name=" + name + ", arguments=<redacted>]";
        }
    }

    @AssertTrue(message = "set either messages or prompt, not both")
    @JsonIgnore
    public boolean isOneInputShape() {
        return (messages != null) != (prompt != null);
    }

    @AssertTrue(message = "settings come from the prompt version and cannot be sent with a prompt")
    @JsonIgnore
    public boolean isSettingsOnlyWithMessages() {
        return prompt == null || settings == null;
    }

    InvocationCommand toCommand() {
        return prompt != null
                ? InvocationCommand.forPrompt(taskClass, prompt.promptId(), prompt.variables())
                : new InvocationCommand(taskClass, toMessages(), toSettings(), null, toTools(), null);
    }

    /**
     * One turn. {@code content} is required except on an ASSISTANT turn that carries {@code toolCalls}; a TOOL turn's
     * content and {@code toolCallId} are checked with the other tool rules.
     */
    public record ChatMessage(@NotNull MessageRole role, @Size(max = 32_000) String content,
                              List<ToolCallInput> toolCalls, String toolCallId) {

        /** The shape before tool calling: role and content only. */
        public ChatMessage(MessageRole role, String content) {
            this(role, content, null, null);
        }

        @AssertTrue(message = "must not be blank")
        @JsonIgnore
        public boolean isContentPresent() {
            if (role == MessageRole.TOOL) {
                return true;
            }
            if (role == MessageRole.ASSISTANT && toolCalls != null && !toolCalls.isEmpty()) {
                return true;
            }
            return content != null && !content.isBlank();
        }

        Message toMessage() {
            List<ToolCall> calls = toolCalls == null ? List.of()
                    : toolCalls.stream().map(ToolCallInput::toToolCall).toList();
            return new Message(role, content == null ? "" : content, calls, toolCallId);
        }

        @Override
        public String toString() {
            return "ChatMessage[role=" + role + ", content=<redacted>, toolCalls="
                    + (toolCalls == null ? 0 : toolCalls.size()) + " redacted, toolCallId=" + toolCallId + "]";
        }
    }

    public record Settings(@DecimalMin("0.0") @DecimalMax("2.0") BigDecimal temperature,
                           @DecimalMin("0.0") @DecimalMax("1.0") BigDecimal topP,
                           @Min(1) @Max(32_000) Integer maxOutputTokens,
                           @Size(max = 4) List<@NotBlank @Size(max = 64) String> stopSequences,
                           Long seed) {

        private static final com.explore.aigateway.core.security.PatternDetector DETECTOR =
                new com.explore.aigateway.core.security.PatternDetector();

        /**
         * Stop sequences go to the provider as sent and are not masked, so one that carries a structured identifier
         * is refused (security review). The value is never echoed.
         */
        @AssertTrue(message = "must not contain a structured identifier")
        @JsonIgnore
        public boolean isStopSequencesFreeOfIdentifiers() {
            return stopSequences == null || stopSequences.stream()
                    .allMatch(s -> s == null || DETECTOR.detect(com.explore.aigateway.core.security.Masker.normalize(s)).isEmpty());
        }

        public GenerationSettings toSettings() {
            return new GenerationSettings(temperature, topP, maxOutputTokens, stopSequences, seed);
        }
    }

    List<Message> toMessages() {
        return messages.stream().map(ChatMessage::toMessage).toList();
    }

    /** Valid only after {@link ToolRequestValidator}: the schema has been checked as an object and sized. */
    List<ToolDefinition> toTools() {
        return tools == null ? List.of() : tools.stream()
                .map(t -> new ToolDefinition(t.name(), t.description(), t.parameters().toString()))
                .toList();
    }

    GenerationSettings toSettings() {
        return settings == null ? GenerationSettings.DEFAULTS : settings.toSettings();
    }

    @Override
    public String toString() {
        return "ChatRequest[taskClass=" + taskClass + ", messages=" + (messages == null ? 0 : messages.size())
                + " redacted, prompt=" + prompt + ", tools=" + (tools == null ? 0 : tools.size()) + "]";
    }
}

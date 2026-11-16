package com.explore.aigateway.api.chat;

import com.explore.aigateway.api.invocation.InvocationCommand;
import com.explore.aigateway.core.invocation.GenerationSettings;
import com.explore.aigateway.core.invocation.Message;
import com.explore.aigateway.core.invocation.MessageRole;
import com.explore.aigateway.core.invocation.TaskClass;
import com.fasterxml.jackson.annotation.JsonIgnore;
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
 */
public record ChatRequest(@NotNull TaskClass taskClass,
                          @Size(min = 1, max = 50) List<@Valid ChatMessage> messages,
                          @Valid Settings settings,
                          @Valid PromptInput prompt) {

    public record PromptInput(@NotBlank @Size(max = 128) String promptId,
                              @Size(max = 32) Map<@NotBlank @Size(max = 64) String, @NotNull @Size(max = 32_000) String> variables) {

        @Override
        public String toString() {
            return "PromptInput[promptId=" + promptId + ", variables=<redacted>]";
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
                : new InvocationCommand(taskClass, toMessages(), toSettings());
    }

    public record ChatMessage(@NotNull MessageRole role, @NotBlank @Size(max = 32_000) String content) {

        Message toMessage() {
            return new Message(role, content);
        }

        @Override
        public String toString() {
            return "ChatMessage[role=" + role + ", content=<redacted>]";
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

    GenerationSettings toSettings() {
        return settings == null ? GenerationSettings.DEFAULTS : settings.toSettings();
    }

    @Override
    public String toString() {
        return "ChatRequest[taskClass=" + taskClass + ", messages=" + (messages == null ? 0 : messages.size())
                + " redacted, prompt=" + prompt + "]";
    }
}

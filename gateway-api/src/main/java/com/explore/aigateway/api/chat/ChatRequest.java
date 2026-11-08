package com.explore.aigateway.api.chat;

import com.explore.aigateway.core.invocation.GenerationSettings;
import com.explore.aigateway.core.invocation.Message;
import com.explore.aigateway.core.invocation.MessageRole;
import com.explore.aigateway.core.invocation.TaskClass;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.List;

/**
 * Request body for {@code POST /api/v1/chat}.
 * <p>
 * There is no tenant field and no model field. Tenant comes from the token; the model is the
 * gateway's routing decision (ADR-6). Unknown JSON properties are rejected globally, so a caller who
 * adds {@code "tenantId"} gets a 400 instead of a false sense that it was honoured.
 */
public record ChatRequest(@NotNull TaskClass taskClass,
                          @NotEmpty @Size(max = 50) List<@Valid ChatMessage> messages,
                          @Valid Settings settings) {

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

        GenerationSettings toSettings() {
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
        return "ChatRequest[taskClass=" + taskClass + ", messages=" + messages.size() + " redacted]";
    }
}

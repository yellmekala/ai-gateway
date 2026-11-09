package com.explore.aigateway.core.invocation;

import java.util.List;
import java.util.Objects;

/**
 * The provider-neutral request every adapter receives.
 * <p>
 * Prompt identity fields are nullable until the prompt registry lands in Phase 2; from then on a
 * request without them is a request whose ledger row cannot say which prompt version was paid for.
 * {@code modelKey} is the gateway's name for the model; {@code providerModelId} is the provider's,
 * taken from the catalogue. The stub never needed the second one; the first real provider did
 * (ADR-15, Phase 3).
 * {@code toString()} is overridden for the same reason as {@link Message}: no payload in logs.
 */
public record NormalizedCompletionRequest(TaskClass taskClass,
                                          String modelKey,
                                          String providerModelId,
                                          String promptId,
                                          Integer promptVersion,
                                          String resolvedPromptChecksum,
                                          List<Message> messages,
                                          GenerationSettings settings) {

    public NormalizedCompletionRequest {
        Objects.requireNonNull(taskClass, "taskClass");
        Objects.requireNonNull(modelKey, "modelKey");
        Objects.requireNonNull(providerModelId, "providerModelId");
        if (messages == null || messages.isEmpty()) {
            throw new IllegalArgumentException("at least one message is required");
        }
        messages = List.copyOf(messages);
        settings = settings == null ? GenerationSettings.DEFAULTS : settings;
    }

    @Override
    public String toString() {
        return "NormalizedCompletionRequest[taskClass=" + taskClass + ", modelKey=" + modelKey
                + ", promptId=" + promptId + ", promptVersion=" + promptVersion
                + ", messages=" + messages.size() + " redacted]";
    }
}

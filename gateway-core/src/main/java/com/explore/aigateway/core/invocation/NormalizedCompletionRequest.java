package com.explore.aigateway.core.invocation;

import java.util.List;
import java.util.Objects;

/**
 * The provider-neutral request every adapter receives.
 * <p>
 * Prompt identity fields are nullable until the prompt registry lands in Phase 2; from then on a
 * request without them is a request whose ledger row cannot say which prompt version was paid for.
 * {@code toString()} is overridden for the same reason as {@link Message}: no payload in logs.
 */
public record NormalizedCompletionRequest(TaskClass taskClass,
                                          String modelKey,
                                          String promptId,
                                          Integer promptVersion,
                                          String resolvedPromptChecksum,
                                          List<Message> messages,
                                          GenerationSettings settings) {

    public NormalizedCompletionRequest {
        Objects.requireNonNull(taskClass, "taskClass");
        Objects.requireNonNull(modelKey, "modelKey");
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

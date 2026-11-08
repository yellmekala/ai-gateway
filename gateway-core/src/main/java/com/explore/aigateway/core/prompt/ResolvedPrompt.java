package com.explore.aigateway.core.prompt;

import com.explore.aigateway.core.invocation.GenerationSettings;
import com.explore.aigateway.core.invocation.Message;

import java.util.List;

/**
 * A prompt version rendered for one call. The ledger takes the identifiers and
 * {@code resolvedChecksum}; the messages go to the provider and nowhere else.
 */
public record ResolvedPrompt(String promptId,
                             int version,
                             String contentChecksum,
                             List<Message> messages,
                             GenerationSettings settings,
                             String resolvedChecksum) {

    public ResolvedPrompt {
        messages = List.copyOf(messages);
    }

    @Override
    public String toString() {
        return "ResolvedPrompt[promptId=" + promptId + ", version=" + version + ", resolvedChecksum="
                + resolvedChecksum + ", messages=" + messages.size() + " redacted]";
    }
}

package com.explore.aigateway.api.invocation;

import com.explore.aigateway.core.invocation.GenerationSettings;
import com.explore.aigateway.core.invocation.Message;
import com.explore.aigateway.core.invocation.TaskClass;

import java.util.List;
import java.util.Map;

/**
 * What the controller hands the service after validation. No tenant: that comes from the token.
 * <p>
 * Exactly one of {@code messages} or {@code prompt} is set. A prompt call names a registered prompt
 * and supplies variables; the messages and settings then come from the tenant's active version, so
 * the ledger can say which reviewed prompt was paid for.
 */
public record InvocationCommand(TaskClass taskClass, List<Message> messages, GenerationSettings settings,
                                PromptCall prompt) {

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

    @Override
    public String toString() {
        return "InvocationCommand[taskClass=" + taskClass + ", messages=" + messages.size() + " redacted, prompt="
                + prompt + "]";
    }
}

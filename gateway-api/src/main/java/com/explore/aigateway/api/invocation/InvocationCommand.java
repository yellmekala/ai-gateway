package com.explore.aigateway.api.invocation;

import com.explore.aigateway.core.invocation.GenerationSettings;
import com.explore.aigateway.core.invocation.Message;
import com.explore.aigateway.core.invocation.TaskClass;

import java.util.List;

/** What the controller hands the service after validation. No tenant: that comes from the token. */
public record InvocationCommand(TaskClass taskClass, List<Message> messages, GenerationSettings settings) {

    public InvocationCommand {
        messages = List.copyOf(messages);
    }

    @Override
    public String toString() {
        return "InvocationCommand[taskClass=" + taskClass + ", messages=" + messages.size() + " redacted]";
    }
}

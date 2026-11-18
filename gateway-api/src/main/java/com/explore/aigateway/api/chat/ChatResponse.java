package com.explore.aigateway.api.chat;

import com.explore.aigateway.api.invocation.InvocationResult;
import com.explore.aigateway.core.invocation.InvocationStatus;
import com.explore.aigateway.core.sensitivity.DataSensitivity;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.UUID;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ChatResponse(UUID invocationId,
                           UUID correlationId,
                           InvocationStatus status,
                           String output,
                           Usage usage,
                           UUID replayOf,
                           String cache,
                           String risk,
                           DataSensitivity dataSensitivity,
                           Integer firstTokenMs) {

    public record Usage(int inputTokens, int outputTokens, String source) {
    }

    static ChatResponse from(InvocationResult r) {
        Usage usage = r.usage() == null ? null
                : new Usage(r.usage().inputTokens(), r.usage().outputTokens(), r.usage().source().name());
        return new ChatResponse(r.invocationId(), r.correlationId(), r.status(), r.output(), usage, r.replayOf(),
                r.cacheTier(), r.riskAction(), r.dataSensitivity(), r.firstTokenMs());
    }

    @Override
    public String toString() {
        return "ChatResponse[invocationId=" + invocationId + ", status=" + status + ", output=<redacted>]";
    }
}

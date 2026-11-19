// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.chat;

import com.explore.aigateway.api.invocation.InvocationResult;
import com.explore.aigateway.core.invocation.FinishReason;
import com.explore.aigateway.core.invocation.InvocationStatus;
import com.explore.aigateway.core.sensitivity.DataSensitivity;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;
import java.util.UUID;

/**
 * Response body for {@code POST /api/v1/chat}. Null fields are omitted.
 * <p>
 * D1.3.1: {@code finishReason} is always present; {@code toolCalls} only when it is {@code TOOL_CALLS}, and then
 * {@code output} may be empty. Tool call arguments are model output: returned here and nowhere else.
 */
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
                           Integer firstTokenMs,
                           FinishReason finishReason,
                           List<ToolCallView> toolCalls) {

    public record Usage(int inputTokens, int outputTokens, String source) {
    }

    public record ToolCallView(String id, String name, String arguments) {

        @Override
        public String toString() {
            return "ToolCallView[id=" + id + ", name=" + name + ", arguments=<redacted>]";
        }
    }

    static ChatResponse from(InvocationResult r) {
        Usage usage = r.usage() == null ? null
                : new Usage(r.usage().inputTokens(), r.usage().outputTokens(), r.usage().source().name());
        List<ToolCallView> calls = r.finishReason() != FinishReason.TOOL_CALLS || r.toolCalls().isEmpty() ? null
                : r.toolCalls().stream().map(c -> new ToolCallView(c.id(), c.name(), c.arguments())).toList();
        return new ChatResponse(r.invocationId(), r.correlationId(), r.status(), r.output(), usage, r.replayOf(),
                r.cacheTier(), r.riskAction(), r.dataSensitivity(), r.firstTokenMs(), r.finishReason(), calls);
    }

    @Override
    public String toString() {
        return "ChatResponse[invocationId=" + invocationId + ", status=" + status + ", finishReason=" + finishReason
                + ", output=<redacted>, toolCalls=" + (toolCalls == null ? 0 : toolCalls.size()) + " redacted]";
    }
}

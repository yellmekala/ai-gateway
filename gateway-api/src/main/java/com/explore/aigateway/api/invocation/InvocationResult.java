// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.invocation;

import com.explore.aigateway.core.invocation.FinishReason;
import com.explore.aigateway.core.invocation.InvocationStatus;
import com.explore.aigateway.core.invocation.ToolCall;
import com.explore.aigateway.core.invocation.UsageReport;
import com.explore.aigateway.core.sensitivity.DataSensitivity;

import java.util.List;
import java.util.UUID;

/**
 * Successful outcome returned to the controller.
 * <p>
 * For an {@code IDEMPOTENT_REPLAY}, {@code output} is null and {@code replayOf} names the original
 * invocation. The gateway does not keep response text outside its caches (no-payload rule), so a
 * replay confirms the original call and its usage rather than resending its words.
 * {@code cacheTier} is L1, L2 or SEMANTIC on a hit, DEGRADED when the cache failed open, else null.
 * {@code riskAction} is ANNOTATE when the request was flagged by injection screening and let through, else null.
 * {@code dataSensitivity} is the level the row carries (null for an idempotent replay, whose row is not classified).
 * {@code firstTokenMs} is the row's first-token time: always null here, because only streams record one.
 * {@code finishReason} (D1.3.1) is why the model stopped: STOP for a cache hit, the original row's value for a replay.
 * {@code toolCalls} (D1.3.1) are present only when it is TOOL_CALLS; a replay never carries them (they were not kept).
 */
public record InvocationResult(UUID invocationId,
                               UUID correlationId,
                               InvocationStatus status,
                               String output,
                               UsageReport usage,
                               UUID replayOf,
                               String cacheTier,
                               String riskAction,
                               DataSensitivity dataSensitivity,
                               Integer firstTokenMs,
                               FinishReason finishReason,
                               List<ToolCall> toolCalls) {

    public InvocationResult {
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
    }

    @Override
    public String toString() {
        return "InvocationResult[invocationId=" + invocationId + ", status=" + status + ", finishReason="
                + finishReason + ", output=<redacted>, toolCalls=" + toolCalls.size() + " redacted]";
    }
}

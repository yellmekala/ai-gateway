package com.explore.aigateway.api.invocation;

import com.explore.aigateway.core.invocation.InvocationStatus;
import com.explore.aigateway.core.invocation.UsageReport;

import java.util.UUID;

/**
 * Successful outcome returned to the controller.
 * <p>
 * For an {@code IDEMPOTENT_REPLAY}, {@code output} is null and {@code replayOf} names the original
 * invocation. The gateway does not keep response text (no-payload rule), so a replay confirms the
 * original call and its usage rather than resending its words. Callers that need the text again
 * keep it on their side; this is stated in the API docs, not discovered in production.
 */
public record InvocationResult(UUID invocationId,
                               UUID correlationId,
                               InvocationStatus status,
                               String output,
                               UsageReport usage,
                               UUID replayOf) {

    @Override
    public String toString() {
        return "InvocationResult[invocationId=" + invocationId + ", status=" + status + ", output=<redacted>]";
    }
}

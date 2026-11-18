package com.explore.aigateway.api.invocation;

import com.explore.aigateway.core.invocation.InvocationStatus;
import com.explore.aigateway.core.invocation.UsageReport;
import com.explore.aigateway.core.sensitivity.DataSensitivity;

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
                               Integer firstTokenMs) {

    @Override
    public String toString() {
        return "InvocationResult[invocationId=" + invocationId + ", status=" + status + ", output=<redacted>]";
    }
}

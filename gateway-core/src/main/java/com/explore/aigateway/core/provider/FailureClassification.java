// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.provider;

import com.explore.aigateway.core.invocation.ExecutionCertainty;
import com.explore.aigateway.core.invocation.InvocationStatus;

import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;

/**
 * An adapter's verdict on a failed call: what status to record, and whether the provider ran it.
 * <p>
 * The executor decides retry and failover from this record, not from an annotation. A declarative
 * {@code @Retry} sees an exception type; it cannot see whether the request bytes had already left
 * the process, and that is the only question that matters before trying again.
 */
public record FailureClassification(InvocationStatus status, ExecutionCertainty certainty, String reason) {

    private static final Set<InvocationStatus> FAILURE_STATUSES = EnumSet.of(
            InvocationStatus.NOT_SENT,
            InvocationStatus.RETRYABLE_FAILURE,
            InvocationStatus.PROVIDER_CONTRACT_FAILURE,
            InvocationStatus.UNKNOWN_OUTCOME,
            InvocationStatus.PARTIAL_STREAM);

    public FailureClassification {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(certainty, "certainty");
        if (!FAILURE_STATUSES.contains(status)) {
            throw new IllegalArgumentException(status + " is not a failure status");
        }
        if (status == InvocationStatus.NOT_SENT && certainty != ExecutionCertainty.NOT_EXECUTED) {
            throw new IllegalArgumentException("NOT_SENT must carry NOT_EXECUTED");
        }
        if (status == InvocationStatus.UNKNOWN_OUTCOME && certainty != ExecutionCertainty.UNKNOWN) {
            throw new IllegalArgumentException("UNKNOWN_OUTCOME must carry UNKNOWN");
        }
        reason = reason == null ? "" : reason;
    }

    /**
     * Only two kinds of failure may be retried or failed over: ones that provably never reached the
     * provider, and ones the provider explicitly told us to retry. Everything else, and above all a
     * post-send timeout, stops here.
     */
    public boolean retryPermitted() {
        return status == InvocationStatus.NOT_SENT || status == InvocationStatus.RETRYABLE_FAILURE;
    }

    public static FailureClassification notSent(String reason) {
        return new FailureClassification(InvocationStatus.NOT_SENT, ExecutionCertainty.NOT_EXECUTED, reason);
    }

    public static FailureClassification unknownOutcome(String reason) {
        return new FailureClassification(InvocationStatus.UNKNOWN_OUTCOME, ExecutionCertainty.UNKNOWN, reason);
    }
}

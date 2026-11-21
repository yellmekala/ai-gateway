// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.idempotency;

import com.explore.aigateway.core.invocation.ExecutionCertainty;
import com.explore.aigateway.core.invocation.InvocationStatus;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * Decisions about idempotency keys, kept free of any store so they can be tested on their own.
 */
public final class IdempotencyPolicy {

    /** What to do with the key once an invocation reaches a terminal status. */
    public enum KeyAction {
        /** The call ran (or provably finished). Later retries replay it. */
        COMPLETE,
        /** The provider may have run it. Hold the key so nobody retries blind. */
        MARK_UNKNOWN,
        /** The call never left this process. Free the key so the client can retry. */
        RELEASE
    }

    private final Duration claimTtl;

    public IdempotencyPolicy(Duration claimTtl) {
        this.claimTtl = Objects.requireNonNull(claimTtl, "claimTtl");
        if (claimTtl.isNegative() || claimTtl.isZero()) {
            throw new IllegalArgumentException("claimTtl must be positive");
        }
    }

    public Instant expiryFor(Instant claimedAt) {
        return claimedAt.plus(claimTtl);
    }

    /** Called after the insert lost the race: translate the row that won into an outcome. */
    public ClaimOutcome onConflict(IdempotencyRecord existing, String fingerprint) {
        if (!existing.requestFingerprint().equals(fingerprint)) {
            return new ClaimOutcome.FingerprintMismatch(existing);
        }
        return switch (existing.state()) {
            case IN_PROGRESS -> new ClaimOutcome.InProgress(existing);
            case COMPLETED -> new ClaimOutcome.Completed(existing);
            case UNKNOWN_OUTCOME -> new ClaimOutcome.PreviouslyUnknown(existing);
        };
    }

    /**
     * As {@link #actionFor(InvocationStatus)}, plus one case the status alone cannot decide: a
     * provider that rejected the request without running it (a bad key, a malformed request). Nothing
     * was charged, so the key is released and the client may retry once the cause is fixed.
     */
    public KeyAction actionFor(InvocationStatus terminal, ExecutionCertainty certainty) {
        if (terminal == InvocationStatus.PROVIDER_CONTRACT_FAILURE && certainty == ExecutionCertainty.NOT_EXECUTED) {
            return KeyAction.RELEASE;
        }
        return actionFor(terminal);
    }

    public KeyAction actionFor(InvocationStatus terminal) {
        return switch (terminal) {
            case UNKNOWN_OUTCOME, PARTIAL_STREAM -> KeyAction.MARK_UNKNOWN;
            // Nothing reached the provider. Holding the key would block an honest retry for no gain.
            case NOT_SENT, RETRYABLE_FAILURE, BUDGET_BLOCKED, GOVERNANCE_UNAVAILABLE -> KeyAction.RELEASE;
            // Refused by policy before anything ran. Replaying it as a success would hide the refusal, so the
            // key is released and a resubmission is screened again (and refused again, unless the policy changed).
            case RISK_BLOCKED, SENSITIVITY_BLOCKED -> KeyAction.RELEASE;
            default -> KeyAction.COMPLETE;
        };
    }
}

// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.idempotency;

/**
 * Result of trying to claim an idempotency key. Sealed so the caller has to handle every branch;
 * a forgotten branch here is a request that executes twice.
 */
public sealed interface ClaimOutcome {

    /** This request owns the key and may proceed. */
    record Claimed() implements ClaimOutcome {
    }

    /** Same request is already running. Caller gets 409. */
    record InProgress(IdempotencyRecord existing) implements ClaimOutcome {
    }

    /** Same request already finished. Replay its recorded outcome, charge nothing. */
    record Completed(IdempotencyRecord existing) implements ClaimOutcome {
    }

    /** Same request ended in an unknown outcome. Surface it; the caller decides, not the gateway. */
    record PreviouslyUnknown(IdempotencyRecord existing) implements ClaimOutcome {
    }

    /** Key reused with a different body. A client bug, answered with 422 and never replayed. */
    record FingerprintMismatch(IdempotencyRecord existing) implements ClaimOutcome {
    }
}

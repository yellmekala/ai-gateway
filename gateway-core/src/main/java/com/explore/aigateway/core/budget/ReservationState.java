// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.budget;

/** Lifecycle of one reservation. Only RESERVED and UNKNOWN_OUTCOME hold capacity. */
public enum ReservationState {
    RESERVED,
    SETTLED,
    RELEASED,
    UNKNOWN_OUTCOME,
    EXPIRED;

    public boolean holdsCapacity() {
        return this == RESERVED || this == UNKNOWN_OUTCOME;
    }
}

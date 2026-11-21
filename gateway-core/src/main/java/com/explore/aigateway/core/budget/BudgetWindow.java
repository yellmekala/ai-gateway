// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.budget;

import java.time.Instant;
import java.util.Objects;

/**
 * A fixed window aligned to the epoch, so every replica computes the same start for the same instant
 * without coordinating. The window ends, and the budget resets, at {@code end}.
 */
public record BudgetWindow(Instant start, Instant end) {

    public BudgetWindow {
        Objects.requireNonNull(start, "start");
        Objects.requireNonNull(end, "end");
        if (!end.isAfter(start)) {
            throw new IllegalArgumentException("window end must be after its start");
        }
    }

    public static BudgetWindow containing(Instant at, int windowSeconds) {
        long epoch = at.getEpochSecond();
        long start = Math.floorDiv(epoch, windowSeconds) * windowSeconds;
        return new BudgetWindow(Instant.ofEpochSecond(start), Instant.ofEpochSecond(start + windowSeconds));
    }
}

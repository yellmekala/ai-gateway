// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.budget;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * One window's authoritative balance. Settled usage and active reservations are kept apart on
 * purpose: a reservation protects concurrent capacity, it is not billed usage.
 * {@code version} increases on every change, so a stale projection can never overwrite a newer one.
 */
public record BudgetUsage(long settledTokens,
                          BigDecimal settledCostUsd,
                          long reservedTokens,
                          BigDecimal reservedCostUsd,
                          long version) {

    public static final BudgetUsage EMPTY = new BudgetUsage(0, BigDecimal.ZERO, 0, BigDecimal.ZERO, 0);

    public BudgetUsage {
        Objects.requireNonNull(settledCostUsd, "settledCostUsd");
        Objects.requireNonNull(reservedCostUsd, "reservedCostUsd");
        if (settledTokens < 0 || reservedTokens < 0 || settledCostUsd.signum() < 0 || reservedCostUsd.signum() < 0) {
            throw new IllegalArgumentException("budget usage cannot be negative");
        }
    }
}

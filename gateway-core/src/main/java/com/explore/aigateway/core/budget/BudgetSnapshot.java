// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.budget;

import java.util.Objects;

/** What the Redis projection holds for one tenant window: the limit in force and the balance. */
public record BudgetSnapshot(BudgetLimit limit, BudgetWindow window, BudgetUsage usage) {

    public BudgetSnapshot {
        Objects.requireNonNull(limit, "limit");
        Objects.requireNonNull(window, "window");
        Objects.requireNonNull(usage, "usage");
    }
}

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

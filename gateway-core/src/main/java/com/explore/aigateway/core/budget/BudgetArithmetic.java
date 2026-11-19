// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.budget;

import java.math.BigDecimal;

/**
 * {@code available = limit − settled − active reservations}, on each axis that has a limit.
 * <p>
 * Pure functions over {@link BigDecimal} and {@code long}; the ArchUnit money rule covers this
 * package. Kept apart from the stores so the arithmetic is tested without a database.
 */
public final class BudgetArithmetic {

    /** Null on an axis means unlimited on that axis. Negative values are real: an overrun stays visible. */
    public record Availability(Long tokens, BigDecimal costUsd) {

        public boolean exhausted() {
            return (tokens != null && tokens <= 0) || (costUsd != null && costUsd.signum() <= 0);
        }

        public boolean covers(long requestTokens, BigDecimal requestCostUsd) {
            return (tokens == null || tokens >= requestTokens)
                    && (costUsd == null || costUsd.compareTo(requestCostUsd) >= 0);
        }
    }

    private BudgetArithmetic() {
    }

    public static Availability available(BudgetLimit limit, BudgetUsage usage) {
        Long tokens = limit.tokenLimit() == null ? null
                : limit.tokenLimit() - usage.settledTokens() - usage.reservedTokens();
        BigDecimal cost = limit.costCeilingUsd() == null ? null
                : limit.costCeilingUsd().subtract(usage.settledCostUsd()).subtract(usage.reservedCostUsd());
        return new Availability(tokens, cost);
    }

    /** Eligibility: may this tenant spend anything at all in this window? Checked before the cache. */
    public static boolean eligible(BudgetLimit limit, BudgetUsage usage) {
        return limit.enforcement() == Enforcement.ALERT_ONLY || !available(limit, usage).exhausted();
    }

    /** Admission: does the window have room for this estimate? Checked under the row lock. */
    public static boolean admits(BudgetLimit limit, BudgetUsage usage, long tokens, BigDecimal costUsd) {
        return limit.enforcement() == Enforcement.ALERT_ONLY || available(limit, usage).covers(tokens, costUsd);
    }
}

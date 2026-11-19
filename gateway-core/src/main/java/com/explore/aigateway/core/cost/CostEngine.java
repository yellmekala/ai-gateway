// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.cost;

import com.explore.aigateway.core.pricing.PriceEntry;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Prices token counts. {@link BigDecimal} only, and one rounding step at the very end.
 * <p>
 * Input, cached input and output are priced at their own rates. {@code inputTokens} includes the
 * cached ones (that is how providers report it), so the uncached part is the difference. Each
 * product is exact; the sum is exact; dividing by 1000 is a decimal point shift and also exact. Only
 * the final value is rounded, half-even, to the eight places the ledger column holds. Rounding each
 * component first would bias every row by up to a few units in the last place, and a bias is what
 * survives aggregation.
 */
public final class CostEngine {

    public static final int SCALE = 8;
    public static final RoundingMode ROUNDING = RoundingMode.HALF_EVEN;

    private static final BigDecimal ZERO = BigDecimal.ZERO.setScale(SCALE, ROUNDING);

    private CostEngine() {
    }

    public static Cost price(int inputTokens, int cachedInputTokens, int outputTokens, PriceEntry price) {
        if (inputTokens < 0 || cachedInputTokens < 0 || outputTokens < 0) {
            throw new IllegalArgumentException("token counts cannot be negative");
        }
        if (cachedInputTokens > inputTokens) {
            throw new IllegalArgumentException("cached input tokens are a subset of input tokens");
        }
        BigDecimal uncached = BigDecimal.valueOf(inputTokens - cachedInputTokens).multiply(price.inputPer1k());
        BigDecimal cached = BigDecimal.valueOf(cachedInputTokens).multiply(price.cachedRate());
        BigDecimal output = BigDecimal.valueOf(outputTokens).multiply(price.outputPer1k());
        BigDecimal amount = uncached.add(cached).add(output).movePointLeft(3).setScale(SCALE, ROUNDING);
        return new Cost(amount, price.pricingVersion(), price.region());
    }

    /** Nothing ran, so nothing is owed. Zero at ledger scale, with the provenance of the model that was chosen. */
    public static Cost zero(PriceEntry price) {
        return new Cost(ZERO, price.pricingVersion(), price.region());
    }

    public static BigDecimal zero() {
        return ZERO;
    }
}

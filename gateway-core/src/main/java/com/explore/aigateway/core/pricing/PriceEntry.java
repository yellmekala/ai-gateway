// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.pricing;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A price for one model in one region, from {@code effectiveFrom} until a later entry replaces it.
 * <p>
 * Entries are never edited. A price change is a new entry with a new {@code pricingVersion}, so a
 * ledger row priced under an old version can still be explained after the price moves.
 * {@code cachedInputPer1k} is null where the provider gives cached input no discount.
 */
public record PriceEntry(UUID id,
                         String modelKey,
                         String pricingVersion,
                         String region,
                         BigDecimal inputPer1k,
                         BigDecimal outputPer1k,
                         BigDecimal cachedInputPer1k,
                         Instant effectiveFrom) {

    public PriceEntry {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(modelKey, "modelKey");
        Objects.requireNonNull(pricingVersion, "pricingVersion");
        Objects.requireNonNull(region, "region");
        Objects.requireNonNull(effectiveFrom, "effectiveFrom");
        requireNonNegative(inputPer1k, "inputPer1k");
        requireNonNegative(outputPer1k, "outputPer1k");
        if (cachedInputPer1k != null) {
            requireNonNegative(cachedInputPer1k, "cachedInputPer1k");
        }
    }

    /** The rate for cached input tokens: the discounted one if the provider has one, else full input. */
    public BigDecimal cachedRate() {
        return cachedInputPer1k != null ? cachedInputPer1k : inputPer1k;
    }

    private static void requireNonNegative(BigDecimal value, String name) {
        Objects.requireNonNull(value, name);
        if (value.signum() < 0) {
            throw new IllegalArgumentException(name + " cannot be negative");
        }
    }
}

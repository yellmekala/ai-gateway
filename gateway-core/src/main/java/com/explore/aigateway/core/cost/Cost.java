// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.cost;

import java.math.BigDecimal;
import java.util.Objects;

/** An amount in USD and the price list it came from. An amount without provenance cannot be audited. */
public record Cost(BigDecimal amountUsd, String pricingVersion, String region) {

    public Cost {
        Objects.requireNonNull(amountUsd, "amountUsd");
        Objects.requireNonNull(pricingVersion, "pricingVersion");
        Objects.requireNonNull(region, "region");
        if (amountUsd.signum() < 0) {
            throw new IllegalArgumentException("cost cannot be negative");
        }
    }
}

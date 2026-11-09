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

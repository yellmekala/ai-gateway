// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.routing;

import com.explore.aigateway.core.catalogue.ModelDescriptor;
import com.explore.aigateway.core.cost.Cost;
import com.explore.aigateway.core.pricing.PriceEntry;

import java.util.Objects;

/**
 * The model chosen for one call, with the price in force and the pre-call estimate.
 * <p>
 * {@code estimatedCost} prices the estimated input plus {@code outputCeiling}, the most output the
 * call can produce. It is the exposure if the call runs, which is what a reservation will hold from
 * Phase 4 and what an unknown outcome leaves unresolved.
 */
public record RoutedModel(ModelDescriptor model,
                          PriceEntry price,
                          int estimatedInputTokens,
                          int outputCeiling,
                          Cost estimatedCost,
                          String reason) {

    public RoutedModel {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(price, "price");
        Objects.requireNonNull(estimatedCost, "estimatedCost");
        Objects.requireNonNull(reason, "reason");
    }
}

// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.catalogue;

import com.explore.aigateway.core.provider.Capability;
import com.explore.aigateway.core.provider.ProviderId;

import com.explore.aigateway.core.sensitivity.DataSensitivity;

import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;

/**
 * One row of the capability catalogue.
 * <p>
 * {@code modelKey} is the gateway's name for a model and the only one that appears on ledger rows;
 * {@code providerModelId} is what the provider calls it. Keeping them apart is what lets a provider
 * rename a model without rewriting history. {@code tokenEncoding} is here because a token is not a
 * token: the estimate for this model must use this model's tokeniser.
 */
public record ModelDescriptor(String modelKey,
                              ProviderId provider,
                              String providerModelId,
                              Set<Capability> capabilities,
                              int contextWindow,
                              int maxOutput,
                              String region,
                              ModelLifecycle lifecycle,
                              boolean fallbackEligible,
                              String tokenEncoding,
                              DataSensitivity maxSensitivity) {

    /** A model that declares nothing is cleared for {@link DataSensitivity#INTERNAL}, never for RESTRICTED (ADR-20). */
    public ModelDescriptor(String modelKey, ProviderId provider, String providerModelId, Set<Capability> capabilities,
                           int contextWindow, int maxOutput, String region, ModelLifecycle lifecycle,
                           boolean fallbackEligible, String tokenEncoding) {
        this(modelKey, provider, providerModelId, capabilities, contextWindow, maxOutput, region, lifecycle,
                fallbackEligible, tokenEncoding, DataSensitivity.INTERNAL);
    }

    public ModelDescriptor {
        Objects.requireNonNull(modelKey, "modelKey");
        Objects.requireNonNull(provider, "provider");
        Objects.requireNonNull(providerModelId, "providerModelId");
        Objects.requireNonNull(region, "region");
        Objects.requireNonNull(lifecycle, "lifecycle");
        Objects.requireNonNull(tokenEncoding, "tokenEncoding");
        Objects.requireNonNull(maxSensitivity, "maxSensitivity");
        capabilities = capabilities == null || capabilities.isEmpty()
                ? Set.of() : Set.copyOf(EnumSet.copyOf(capabilities));
        if (contextWindow <= 0 || maxOutput <= 0 || maxOutput > contextWindow) {
            throw new IllegalArgumentException("model limits must be positive and maxOutput <= contextWindow");
        }
    }

    public boolean supports(Set<Capability> required) {
        return capabilities.containsAll(required);
    }
}

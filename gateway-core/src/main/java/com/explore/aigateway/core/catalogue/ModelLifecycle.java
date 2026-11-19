// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.catalogue;

/**
 * Where a model is in the provider's schedule. A deprecated model still serves; a retired one is
 * never selected, whatever the configuration says.
 */
public enum ModelLifecycle {
    ACTIVE,
    DEPRECATED,
    RETIRED;

    public boolean servable() {
        return this != RETIRED;
    }
}

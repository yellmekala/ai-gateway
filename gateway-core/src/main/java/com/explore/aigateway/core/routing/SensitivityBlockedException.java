// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.routing;

import com.explore.aigateway.core.sensitivity.DataSensitivity;

import java.util.List;

/**
 * No model that is cleared for this request's sensitivity level can take it (ADR-20). A model that would otherwise
 * have served was left out because it is not cleared, and the request is refused rather than sent to it.
 */
public final class SensitivityBlockedException extends NoEligibleModelException {

    private final DataSensitivity level;

    public SensitivityBlockedException(List<String> reasons, DataSensitivity level) {
        super(reasons);
        this.level = level;
    }

    public DataSensitivity level() {
        return level;
    }
}

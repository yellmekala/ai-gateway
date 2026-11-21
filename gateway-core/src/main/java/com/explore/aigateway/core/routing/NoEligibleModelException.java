// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.routing;

import java.util.List;

/**
 * No configured model can take this call. The reasons name model keys and catalogue facts only,
 * never request content, so they are safe to log and to return.
 */
public class NoEligibleModelException extends RuntimeException {

    private final List<String> reasons;

    public NoEligibleModelException(List<String> reasons) {
        super("no eligible model: " + String.join("; ", reasons));
        this.reasons = List.copyOf(reasons);
    }

    public List<String> reasons() {
        return reasons;
    }
}

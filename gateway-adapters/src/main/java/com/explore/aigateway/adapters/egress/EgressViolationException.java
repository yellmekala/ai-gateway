// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.egress;

/** A configured destination broke an egress rule. Thrown at startup, so a bad base URL stops the deploy. */
public class EgressViolationException extends RuntimeException {

    public EgressViolationException(String message) {
        super(message);
    }
}

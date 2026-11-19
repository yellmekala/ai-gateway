// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.budget;

/** Redis could not be reached or did not answer in time. The outcome of a write is unknown. */
public class ProjectionUnavailableException extends RuntimeException {

    public ProjectionUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}

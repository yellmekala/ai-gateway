// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.eval;

/**
 * Outcome of one assertion. {@code reason} is a short code, never a fragment of the output: the
 * failing-case list in an evaluation run is stored and returned, and model output is payload.
 */
public record AssertionResult(boolean passed, String reason) {

    public static final String OK = "OK";

    public static AssertionResult pass() {
        return new AssertionResult(true, OK);
    }

    public static AssertionResult fail(String reason) {
        return new AssertionResult(false, reason);
    }
}

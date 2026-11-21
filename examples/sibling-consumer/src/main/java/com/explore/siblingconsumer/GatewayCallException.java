// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.siblingconsumer;

import java.util.Set;

/**
 * The gateway refused or failed a call. Carries the status and the gateway's error code, never the response text.
 * {@link #retryable()} is true only where a retry <em>with the same idempotency key</em> cannot charge twice.
 */
public class GatewayCallException extends RuntimeException {

    /**
     * Codes after which the same key may be sent again: the gateway refused before any provider ran, or says the
     * provider did not run. UNKNOWN_OUTCOME and IDEMPOTENCY_UNKNOWN_OUTCOME are deliberately absent.
     */
    private static final Set<String> RETRYABLE = Set.of("RATE_LIMITED", "GOVERNANCE_UNAVAILABLE",
            "IDEMPOTENCY_IN_PROGRESS", "MODEL_UNAVAILABLE", "TENANT_CONCURRENCY_LIMIT", "NOT_SENT", "RETRYABLE_FAILURE");

    private final int status;
    private final String code;
    private final boolean retryable;

    public GatewayCallException(int status, String code, boolean retryable) {
        super("gateway call failed: " + status + " " + code, null, false, false);
        this.status = status;
        this.code = code;
        this.retryable = retryable;
    }

    static boolean retryableCode(String code) {
        return RETRYABLE.contains(code);
    }

    public int status() {
        return status;
    }

    public String code() {
        return code;
    }

    public boolean retryable() {
        return retryable;
    }
}

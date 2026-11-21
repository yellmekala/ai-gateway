// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.budget;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

/** What to hold: the estimate for the most expensive model the call may use. */
public record ReservationRequest(String tenantId,
                                 String idempotencyKey,
                                 String modelKey,
                                 long tokens,
                                 BigDecimal costUsd,
                                 Instant at,
                                 Instant expiresAt) {

    public ReservationRequest {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(modelKey, "modelKey");
        Objects.requireNonNull(costUsd, "costUsd");
        Objects.requireNonNull(at, "at");
        Objects.requireNonNull(expiresAt, "expiresAt");
    }
}

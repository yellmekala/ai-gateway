// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.budget;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Capacity held for one call between the reservation commit and its settlement or release. */
public record Reservation(UUID id,
                          String tenantId,
                          Instant windowStart,
                          String idempotencyKey,
                          String modelKey,
                          long estimatedTokens,
                          BigDecimal estimatedCostUsd,
                          ReservationState state,
                          boolean projected,
                          Instant reservedAt,
                          Instant expiresAt) {

    public Reservation {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(windowStart, "windowStart");
        Objects.requireNonNull(modelKey, "modelKey");
        Objects.requireNonNull(estimatedCostUsd, "estimatedCostUsd");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(reservedAt, "reservedAt");
        Objects.requireNonNull(expiresAt, "expiresAt");
        if (estimatedTokens < 0 || estimatedCostUsd.signum() < 0) {
            throw new IllegalArgumentException("a reservation cannot be negative");
        }
    }
}

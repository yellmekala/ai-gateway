// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.idempotency;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record IdempotencyRecord(String tenantId,
                                String idempotencyKey,
                                String requestFingerprint,
                                IdempotencyState state,
                                UUID ledgerId,
                                Instant claimedAt,
                                Instant expiresAt) {

    public IdempotencyRecord {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        Objects.requireNonNull(requestFingerprint, "requestFingerprint");
        Objects.requireNonNull(state, "state");
    }
}

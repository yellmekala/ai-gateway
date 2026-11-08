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

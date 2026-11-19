// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.idempotency;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Persistence for idempotency claims. Every method takes the tenant.
 * <p>
 * {@link #tryInsert} must rely on the store's unique constraint on (tenant, key). A
 * check-then-insert in application code races under concurrency; the constraint does not.
 */
public interface IdempotencyStore {

    /** Insert an IN_PROGRESS claim. Returns false if the (tenant, key) pair already exists. */
    boolean tryInsert(String tenantId, String key, String fingerprint, Instant claimedAt, Instant expiresAt);

    Optional<IdempotencyRecord> find(String tenantId, String key);

    void markCompleted(String tenantId, String key, UUID ledgerId, Instant completedAt);

    void markUnknown(String tenantId, String key, UUID ledgerId, Instant completedAt);

    /** Remove a claim for a call that provably never executed, so the client may retry with the same key. */
    void release(String tenantId, String key);

    /**
     * A claim whose call may have run but never finished (the process stopped mid-call). Marked
     * unknown, never released: releasing would invite a blind retry of a call that may have billed.
     */
    default void markStrandedUnknown(String tenantId, String key, Instant at) {
        markUnknown(tenantId, key, null, at);
    }

    /**
     * System scan for the reconciler, across tenants: claims still IN_PROGRESS that were taken before
     * {@code claimedBefore}, marked UNKNOWN_OUTCOME. Returns what it marked, for the audit trail.
     */
    java.util.List<IdempotencyRecord> markStaleInProgressUnknown(Instant claimedBefore, Instant at);
}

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
}

package com.explore.aigateway.adapters.persistence.idempotency;

import com.explore.aigateway.core.idempotency.IdempotencyRecord;
import com.explore.aigateway.core.idempotency.IdempotencyState;
import com.explore.aigateway.core.idempotency.IdempotencyStore;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Component
public class JpaIdempotencyStore implements IdempotencyStore {

    private final IdempotencyJpaRepository repository;

    public JpaIdempotencyStore(IdempotencyJpaRepository repository) {
        this.repository = repository;
    }

    /**
     * Runs in its own transaction and commits before the provider is called, so a concurrent request
     * with the same key sees the claim immediately rather than after the provider returns.
     */
    @Override
    @Transactional
    public boolean tryInsert(String tenantId, String key, String fingerprint, Instant claimedAt, Instant expiresAt) {
        return repository.insertIfAbsent(UUID.randomUUID(), tenantId, key, fingerprint, claimedAt, expiresAt) == 1;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<IdempotencyRecord> find(String tenantId, String key) {
        return repository.findByTenantIdAndIdempotencyKey(tenantId, key).map(IdempotencyEntity::toRecord);
    }

    @Override
    @Transactional
    public void markCompleted(String tenantId, String key, UUID ledgerId, Instant completedAt) {
        repository.finish(tenantId, key, IdempotencyState.COMPLETED, ledgerId, completedAt);
    }

    @Override
    @Transactional
    public void markUnknown(String tenantId, String key, UUID ledgerId, Instant completedAt) {
        repository.finish(tenantId, key, IdempotencyState.UNKNOWN_OUTCOME, ledgerId, completedAt);
    }

    @Override
    @Transactional
    public void release(String tenantId, String key) {
        repository.deleteInProgress(tenantId, key);
    }
}

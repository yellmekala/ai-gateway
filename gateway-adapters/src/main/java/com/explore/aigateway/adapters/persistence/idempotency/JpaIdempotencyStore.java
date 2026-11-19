// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.persistence.idempotency;

import com.explore.aigateway.core.idempotency.IdempotencyRecord;
import com.explore.aigateway.core.idempotency.IdempotencyState;
import com.explore.aigateway.core.idempotency.IdempotencyStore;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Component
public class JpaIdempotencyStore implements IdempotencyStore {

    private final IdempotencyJpaRepository repository;
    private final JdbcClient jdbc;

    public JpaIdempotencyStore(IdempotencyJpaRepository repository, DataSource dataSource) {
        this.repository = repository;
        this.jdbc = JdbcClient.create(dataSource);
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

    /** Reconciler-only scan, deliberately outside the tenant-scoped repository. */
    @Override
    @Transactional
    public List<IdempotencyRecord> markStaleInProgressUnknown(Instant claimedBefore, Instant at) {
        return jdbc.sql("""
                        UPDATE idempotency_record
                           SET state = 'UNKNOWN_OUTCOME', completed_at = :at
                         WHERE state = 'IN_PROGRESS' AND claimed_at < :before
                     RETURNING tenant_id, idempotency_key, request_fingerprint, claimed_at, expires_at
                        """)
                .param("at", at.atOffset(ZoneOffset.UTC))
                .param("before", claimedBefore.atOffset(ZoneOffset.UTC))
                .query((rs, n) -> new IdempotencyRecord(rs.getString("tenant_id"), rs.getString("idempotency_key"),
                        rs.getString("request_fingerprint"), IdempotencyState.UNKNOWN_OUTCOME, null,
                        rs.getTimestamp("claimed_at").toInstant(), rs.getTimestamp("expires_at").toInstant()))
                .list();
    }
}

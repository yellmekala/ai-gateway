package com.explore.aigateway.adapters.persistence.idempotency;

import com.explore.aigateway.core.idempotency.IdempotencyRecord;
import com.explore.aigateway.core.idempotency.IdempotencyState;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * Read model for an idempotency claim. Inserts and state changes go through explicit queries on
 * {@link IdempotencyJpaRepository}, so this class has no setters.
 */
@Entity
@Table(name = "idempotency_record")
public class IdempotencyEntity {

    @Id
    private UUID id;
    private String tenantId;
    private String idempotencyKey;
    private String requestFingerprint;
    @Enumerated(EnumType.STRING)
    private IdempotencyState state;
    private UUID ledgerId;
    private Instant claimedAt;
    private Instant completedAt;
    private Instant expiresAt;

    protected IdempotencyEntity() {
    }

    IdempotencyRecord toRecord() {
        return new IdempotencyRecord(tenantId, idempotencyKey, requestFingerprint, state, ledgerId, claimedAt,
                expiresAt);
    }
}

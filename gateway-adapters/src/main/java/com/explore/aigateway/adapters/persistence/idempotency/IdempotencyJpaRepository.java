// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.persistence.idempotency;

import com.explore.aigateway.core.idempotency.IdempotencyState;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Marker {@link Repository} only; every statement names the tenant.
 * <p>
 * The claim uses {@code ON CONFLICT DO NOTHING} and reports the row count. A plain insert that
 * hits the unique constraint would raise inside the transaction and, on Postgres, poison it for the
 * follow-up SELECT. Either way the unique constraint is what decides the race.
 */
public interface IdempotencyJpaRepository extends Repository<IdempotencyEntity, UUID> {

    @Modifying
    @Query(value = """
            INSERT INTO idempotency_record
                (id, tenant_id, idempotency_key, request_fingerprint, state, claimed_at, expires_at)
            VALUES (:id, :tenantId, :key, :fingerprint, 'IN_PROGRESS', :claimedAt, :expiresAt)
            ON CONFLICT (tenant_id, idempotency_key) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(@Param("id") UUID id,
                       @Param("tenantId") String tenantId,
                       @Param("key") String key,
                       @Param("fingerprint") String fingerprint,
                       @Param("claimedAt") Instant claimedAt,
                       @Param("expiresAt") Instant expiresAt);

    Optional<IdempotencyEntity> findByTenantIdAndIdempotencyKey(String tenantId, String idempotencyKey);

    @Modifying
    @Query("""
            update IdempotencyEntity e
               set e.state = :state, e.ledgerId = :ledgerId, e.completedAt = :completedAt
             where e.tenantId = :tenantId and e.idempotencyKey = :key and e.state = 'IN_PROGRESS'
            """)
    int finish(@Param("tenantId") String tenantId,
               @Param("key") String key,
               @Param("state") IdempotencyState state,
               @Param("ledgerId") UUID ledgerId,
               @Param("completedAt") Instant completedAt);

    @Modifying
    @Query("""
            delete from IdempotencyEntity e
             where e.tenantId = :tenantId and e.idempotencyKey = :key and e.state = 'IN_PROGRESS'
            """)
    int deleteInProgress(@Param("tenantId") String tenantId, @Param("key") String key);
}

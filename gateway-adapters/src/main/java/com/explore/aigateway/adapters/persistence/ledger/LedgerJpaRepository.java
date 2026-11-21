// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.persistence.ledger;

import org.springframework.data.repository.Repository;

import java.util.Optional;
import java.util.UUID;

/**
 * Extends the marker {@link Repository}, not {@code JpaRepository}. The richer interfaces inherit
 * {@code findById}, {@code findAll} and {@code deleteById}: tenant-blind reads and a delete on an
 * append-only table. Every method here is declared on purpose, and every read takes the tenant.
 */
public interface LedgerJpaRepository extends Repository<LedgerEntity, LedgerEntityId> {

    LedgerEntity save(LedgerEntity entity);

    Optional<LedgerEntity> findByTenantIdAndId(String tenantId, UUID id);

    Optional<LedgerEntity> findFirstByTenantIdAndCorrelationIdOrderByCreatedAtDesc(String tenantId, UUID correlationId);

    long countByTenantIdAndCorrelationId(String tenantId, UUID correlationId);
}

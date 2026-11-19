// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.persistence.ledger;

import com.explore.aigateway.core.ledger.LedgerEntry;
import com.explore.aigateway.core.ledger.LedgerStore;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.UUID;

@Component
public class JpaLedgerStore implements LedgerStore {

    private final LedgerJpaRepository repository;

    public JpaLedgerStore(LedgerJpaRepository repository) {
        this.repository = repository;
    }

    @Override
    public void append(LedgerEntry entry) {
        repository.save(LedgerEntity.from(entry));
    }

    @Override
    public Optional<LedgerEntry> findById(String tenantId, UUID id) {
        return repository.findByTenantIdAndId(tenantId, id).map(LedgerEntity::toEntry);
    }

    @Override
    public Optional<LedgerEntry> findByCorrelationId(String tenantId, UUID correlationId) {
        return repository.findFirstByTenantIdAndCorrelationIdOrderByCreatedAtDesc(tenantId, correlationId)
                .map(LedgerEntity::toEntry);
    }
}

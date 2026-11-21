// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.ledger;

import com.explore.aigateway.adapters.persistence.ledger.JpaLedgerStore;
import com.explore.aigateway.core.ledger.LedgerEntry;
import com.explore.aigateway.core.ledger.LedgerStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The ledger store, observed after commit. Every path that ends an invocation appends exactly one ledger row
 * (ADR-4), so anything that hangs off the committed row sees each invocation exactly once, whichever path it took,
 * without the invocation service knowing it exists. Two things do (Phase 9 and 10): the console's live-feed hint
 * and the invocation metrics.
 * <p>
 * After commit, not at append: a row a rollback removed is never announced and never counted, so the counters
 * can be reconciled against the ledger itself ({@code MetricLedgerAgreementIT}).
 */
@Primary
@Component
public class ObservedLedgerStore implements LedgerStore {

    private static final Logger log = LoggerFactory.getLogger(ObservedLedgerStore.class);

    private final JpaLedgerStore delegate;
    private final List<LedgerCommitListener> listeners;

    public ObservedLedgerStore(JpaLedgerStore delegate, List<LedgerCommitListener> listeners) {
        this.delegate = delegate;
        this.listeners = List.copyOf(listeners);
    }

    @Override
    public void append(LedgerEntry entry) {
        delegate.append(entry);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    notifyListeners(entry);
                }
            });
        } else {
            notifyListeners(entry);
        }
    }

    private void notifyListeners(LedgerEntry entry) {
        for (LedgerCommitListener listener : listeners) {
            try {
                listener.committed(entry);
            } catch (RuntimeException e) {
                // The row is durable already. Telemetry about it must not turn a recorded call into an error.
                log.warn("Ledger listener {} failed ({})", listener.getClass().getSimpleName(),
                        e.getClass().getSimpleName());
            }
        }
    }

    @Override
    public Optional<LedgerEntry> findById(String tenantId, UUID id) {
        return delegate.findById(tenantId, id);
    }

    @Override
    public Optional<LedgerEntry> findByCorrelationId(String tenantId, UUID correlationId) {
        return delegate.findByCorrelationId(tenantId, correlationId);
    }
}

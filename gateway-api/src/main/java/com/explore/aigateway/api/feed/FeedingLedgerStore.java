package com.explore.aigateway.api.feed;

import com.explore.aigateway.adapters.persistence.ledger.JpaLedgerStore;
import com.explore.aigateway.core.ledger.LedgerEntry;
import com.explore.aigateway.core.ledger.LedgerStore;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Optional;
import java.util.UUID;

/**
 * The ledger store with a live-feed hint after commit. The hint is announced only once the row is durable, so the
 * console is never told about a row a rollback removed; if the transaction rolls back, nothing is announced.
 * Every append path gets the hint without the invocation service knowing the feed exists.
 */
@Primary
@Component
public class FeedingLedgerStore implements LedgerStore {

    private final JpaLedgerStore delegate;
    private final LiveFeed feed;

    public FeedingLedgerStore(JpaLedgerStore delegate, LiveFeed feed) {
        this.delegate = delegate;
        this.feed = feed;
    }

    @Override
    public void append(LedgerEntry entry) {
        delegate.append(entry);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    feed.announce(entry);
                }
            });
        } else {
            feed.announce(entry);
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

package com.explore.aigateway.core.ledger;

import java.util.Optional;
import java.util.UUID;

/**
 * Append-only access to the invocation ledger.
 * <p>
 * There is an append and there are tenant-scoped reads. There is no update and no delete, and adding
 * either would be a design change, not a convenience. Retention drops partitions.
 */
public interface LedgerStore {

    void append(LedgerEntry entry);

    Optional<LedgerEntry> findById(String tenantId, UUID id);

    Optional<LedgerEntry> findByCorrelationId(String tenantId, UUID correlationId);
}

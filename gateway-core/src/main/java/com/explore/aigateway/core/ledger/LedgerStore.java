// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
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

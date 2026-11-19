// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.ledger;

import com.explore.aigateway.core.ledger.LedgerEntry;

/**
 * Told about a ledger row once the transaction that wrote it has committed, and never about a row a rollback
 * removed. Listeners run on the committing thread, after the commit: they must be quick, must not write to the
 * database, and a failure in one is contained ({@link ObservedLedgerStore}) so it can neither undo the row nor
 * fail the call that wrote it.
 */
@FunctionalInterface
public interface LedgerCommitListener {

    void committed(LedgerEntry row);
}

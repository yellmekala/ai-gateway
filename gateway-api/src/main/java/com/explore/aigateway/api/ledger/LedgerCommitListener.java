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

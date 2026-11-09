package com.explore.aigateway.core.security;

/** Append-only. Called inside the transaction that writes the ledger row, so the two cannot disagree. */
public interface SecurityAuditStore {

    void append(SecurityAuditEntry entry);
}

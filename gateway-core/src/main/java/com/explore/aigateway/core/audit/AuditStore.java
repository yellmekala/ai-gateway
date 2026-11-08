package com.explore.aigateway.core.audit;

/** Append-only. There is no read port yet; the console reads audit in Phase 9. */
public interface AuditStore {

    void append(AuditEvent event);
}

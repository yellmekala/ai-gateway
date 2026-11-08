package com.explore.aigateway.core.outbox;

/**
 * Append-only from the application's side. The relay (Phase 8) marks rows published; nothing in the
 * request path reads them.
 */
public interface OutboxStore {

    void append(OutboxEvent event);
}

// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.outbox;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * One event waiting to be published, written in the same transaction as the fact it reports.
 * <p>
 * Nothing publishes these before Phase 8. They are still written from Phase 2, so that when the
 * relay arrives every ledger row since then already has its event, and nothing has to be backfilled
 * from a table that was never meant to be replayed.
 * <p>
 * {@code payload} carries identifiers, enum names, counts and decimal strings only. See
 * {@link OutboxEvents} for the builders and the allow-lists they enforce.
 */
public record OutboxEvent(UUID id,
                          String tenantId,
                          String aggregateType,
                          UUID aggregateId,
                          String topic,
                          String eventType,
                          int schemaVersion,
                          UUID correlationId,
                          Map<String, Object> payload,
                          Instant createdAt) {

    public OutboxEvent {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(aggregateType, "aggregateType");
        Objects.requireNonNull(aggregateId, "aggregateId");
        Objects.requireNonNull(topic, "topic");
        Objects.requireNonNull(eventType, "eventType");
        Objects.requireNonNull(createdAt, "createdAt");
        if (schemaVersion < 1) {
            throw new IllegalArgumentException("schemaVersion starts at 1");
        }
        // Insertion order kept so the stored JSON reads like the contract in EVENTS.md.
        payload = payload == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(payload));
        if (payload.containsValue(null)) {
            throw new IllegalArgumentException("payload values cannot be null; leave the key out instead");
        }
    }
}

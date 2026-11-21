// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.outbox;

import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * One pass of the outbox relay (FLOWS.md flow 8, plan 8.1): claim a batch, refuse what may not leave, publish
 * the rest, record every outcome.
 * <p>
 * Delivery is at-least-once. The relay never deletes on publish; retention removes published rows only after
 * the replay window ({@link OutboxRetention}). Every replica may run it: {@code SKIP LOCKED} gives each its own
 * rows, so two relays never publish the same row in the same pass.
 */
public final class OutboxRelay {

    private final OutboxRelayStore store;
    private final EventPublisher publisher;
    private final Clock clock;
    private final int batchSize;
    private final int poisonThreshold;

    public OutboxRelay(OutboxRelayStore store, EventPublisher publisher, Clock clock, int batchSize,
                       int poisonThreshold) {
        this.store = Objects.requireNonNull(store, "store");
        this.publisher = Objects.requireNonNull(publisher, "publisher");
        this.clock = Objects.requireNonNull(clock, "clock");
        if (batchSize < 1 || poisonThreshold < 1) {
            throw new IllegalArgumentException("batchSize and poisonThreshold must be positive");
        }
        this.batchSize = batchSize;
        this.poisonThreshold = poisonThreshold;
    }

    public OutboxRelayStore.BatchResult runOnce() {
        return store.relayBatch(batchSize, poisonThreshold, this::publishAllowed);
    }

    public int poisonThreshold() {
        return poisonThreshold;
    }

    private Map<UUID, PublishOutcome> publishAllowed(List<OutboxEvent> claimed) {
        Map<UUID, PublishOutcome> outcomes = new HashMap<>();
        List<OutboxEvent> allowed = new ArrayList<>(claimed.size());
        for (OutboxEvent event : claimed) {
            List<String> problems = EventPayloadPolicy.violations(event);
            if (problems.isEmpty()) {
                allowed.add(event);
            } else {
                // The code names the first offending key and kind, never a value.
                outcomes.put(event.id(), new PublishOutcome.Rejected("PAYLOAD_POLICY: " + problems.get(0)));
            }
        }
        if (!allowed.isEmpty()) {
            Map<UUID, PublishOutcome> published = publisher.publish(allowed, clock.instant());
            for (OutboxEvent event : allowed) {
                // An event the publisher said nothing about was not acknowledged: treat it as a broker failure.
                outcomes.put(event.id(), published.getOrDefault(event.id(),
                        new PublishOutcome.Failed("NO_OUTCOME", false)));
            }
        }
        return outcomes;
    }
}

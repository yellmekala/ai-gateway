// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.ops;

import com.explore.aigateway.api.config.GatewayProperties;
import com.explore.aigateway.core.outbox.OutboxRelayStore;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Outbox backlog as gauges: pending rows, poisoned rows, and the age of the oldest pending row (EVENTS.md section
 * 3: a growing gap between occurring and producing means the relay is behind). Refreshed on a schedule, not on
 * every scrape, so a scrape never runs a query. No labels: per-tenant backlog would be a label per tenant.
 * <p>
 * Registered whether or not the relay runs: with the relay off, a growing pending count is exactly what an
 * operator should see.
 */
@Component
public class OutboxBacklogGauges {

    private final OutboxRelayStore store;
    private final int poisonThreshold;
    private final Clock clock;
    private final AtomicLong pending = new AtomicLong();
    private final AtomicLong poisoned = new AtomicLong();
    private final AtomicLong oldestAgeSeconds = new AtomicLong();

    public OutboxBacklogGauges(OutboxRelayStore store, GatewayProperties properties, Clock clock, MeterRegistry meters) {
        this.store = store;
        this.poisonThreshold = properties.outbox().relay().poisonThreshold();
        this.clock = clock;
        Gauge.builder("gateway.outbox.pending", pending, AtomicLong::get).register(meters);
        Gauge.builder("gateway.outbox.poisoned", poisoned, AtomicLong::get).register(meters);
        Gauge.builder("gateway.outbox.oldest.pending.age", oldestAgeSeconds, AtomicLong::get)
                .baseUnit("seconds").register(meters);
    }

    @Scheduled(fixedDelay = 15_000, initialDelay = 5_000)
    public void refresh() {
        try {
            OutboxRelayStore.Backlog backlog = store.backlog(poisonThreshold);
            pending.set(backlog.pending());
            poisoned.set(backlog.poisoned());
            oldestAgeSeconds.set(backlog.oldestPending()
                    .map(at -> Math.max(0, Duration.between(at, clock.instant()).toSeconds())).orElse(0L));
        } catch (RuntimeException e) {
            // Keep the last values; a stale gauge is better than a gap that looks like zero.
        }
    }
}

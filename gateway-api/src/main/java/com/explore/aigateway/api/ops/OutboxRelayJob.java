// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.ops;

import com.explore.aigateway.adapters.kafka.KafkaTopics;
import com.explore.aigateway.api.config.GatewayProperties;
import com.explore.aigateway.core.outbox.OutboxRelay;
import com.explore.aigateway.core.outbox.OutboxRelayStore;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Runs the outbox relay on a fixed delay (FLOWS.md flow 8). Every replica may run it; {@code SKIP LOCKED} keeps
 * them off each other's rows.
 * <p>
 * One tick drains up to ten batches, so a backlog after a broker outage clears in seconds without one tick
 * running for minutes. Topic creation is retried here until it succeeds once: the gateway must start, and serve,
 * while the broker is down.
 * <p>
 * Alerting: a newly poisoned row is logged at ERROR with the owning team, and counted. A broker outage is logged
 * once when it starts and once when it ends, not on every tick.
 */
@Component
@ConditionalOnProperty(prefix = "gateway.outbox.relay", name = "enabled", havingValue = "true")
public class OutboxRelayJob {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelayJob.class);
    private static final int MAX_BATCHES_PER_TICK = 10;

    private final OutboxRelay relay;
    private final GatewayProperties.Outbox.Relay config;
    private final Counter published;
    private final Counter deferred;
    private final Counter failed;
    private final Counter poisoned;
    private volatile boolean topicsReady;
    private volatile boolean brokerDown;

    public OutboxRelayJob(OutboxRelay relay, GatewayProperties properties, MeterRegistry meters) {
        this.relay = relay;
        this.config = properties.outbox().relay();
        this.topicsReady = !config.createTopics();
        // Counters by outcome only: no tenant, topic or event id as a label.
        this.published = meters.counter("gateway.outbox.relay.events", "outcome", "published");
        this.deferred = meters.counter("gateway.outbox.relay.events", "outcome", "deferred");
        this.failed = meters.counter("gateway.outbox.relay.events", "outcome", "failed");
        this.poisoned = meters.counter("gateway.outbox.relay.poisoned");
    }

    @Scheduled(fixedDelayString = "${gateway.outbox.relay.interval}", initialDelayString = "${gateway.outbox.relay.interval}")
    public void tick() {
        if (!topicsReady) {
            try {
                var created = KafkaTopics.ensure(config.bootstrapServers(), (short) config.replicationFactor(),
                        Duration.ofSeconds(5));
                topicsReady = true;
                log.info("Outbox relay: topics ready (created now: {})", created);
            } catch (RuntimeException e) {
                noteBrokerDown(e.getClass().getSimpleName());
                return;
            }
        }
        try {
            for (int i = 0; i < MAX_BATCHES_PER_TICK; i++) {
                OutboxRelayStore.BatchResult pass = relay.runOnce();
                record(pass);
                if (pass.claimed() < config.batchSize() || pass.deferred() > 0) {
                    return;
                }
            }
        } catch (RuntimeException e) {
            // Database trouble: the rows are safe where they are; try again next tick.
            log.warn("Outbox relay pass failed: {}", e.getClass().getSimpleName());
        }
    }

    private void record(OutboxRelayStore.BatchResult pass) {
        published.increment(pass.published());
        deferred.increment(pass.deferred());
        failed.increment(pass.failed() + pass.rejected());
        if (pass.newlyPoisoned() > 0) {
            poisoned.increment(pass.newlyPoisoned());
            log.error("Outbox: {} event(s) poisoned and no longer retried; they need an operator decision "
                    + "(GET /api/v1/admin/outbox/poison). owner={}", pass.newlyPoisoned(), config.alertOwner());
        }
        if (pass.deferred() > 0) {
            noteBrokerDown("publish deferred");
        } else if (pass.published() > 0 && brokerDown) {
            brokerDown = false;
            log.info("Outbox relay: broker reachable again; backlog publishing");
        }
    }

    private void noteBrokerDown(String why) {
        if (!brokerDown) {
            brokerDown = true;
            log.warn("Outbox relay: broker unavailable ({}); events stay in Postgres and are published when it "
                    + "returns. Serving is unaffected. owner={}", why, config.alertOwner());
        }
    }
}

// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.ops;

import com.explore.aigateway.api.config.GatewayProperties;
import com.explore.aigateway.core.outbox.OutboxRelayStore;
import com.explore.aigateway.core.outbox.OutboxRetention;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;

/**
 * Deletes outbox rows that were published longer ago than the replay window (plan 8.1). Unpublished rows are
 * never deleted: the SQL requires a publish marker. Deletes in bounded batches so one run cannot hold a long
 * lock or bloat a transaction.
 */
@Component
public class OutboxRetentionJob {

    private static final Logger log = LoggerFactory.getLogger(OutboxRetentionJob.class);
    private static final int MAX_BATCHES_PER_RUN = 20;

    private final OutboxRelayStore store;
    private final OutboxRetention retention;
    private final int batchLimit;
    private final Clock clock;

    public OutboxRetentionJob(OutboxRelayStore store, OutboxRetention retention, GatewayProperties properties,
                              Clock clock) {
        this.store = store;
        this.retention = retention;
        this.batchLimit = properties.outbox().retention().batchLimit();
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${gateway.outbox.retention.interval}",
            initialDelayString = "${gateway.outbox.retention.interval}")
    public int run() {
        int total = 0;
        try {
            for (int i = 0; i < MAX_BATCHES_PER_RUN; i++) {
                int deleted = store.deletePublishedBefore(retention.cutoff(clock.instant()), batchLimit);
                total += deleted;
                if (deleted < batchLimit) {
                    break;
                }
            }
            if (total > 0) {
                log.info("Outbox retention: deleted {} row(s) published before the {} replay window",
                        total, retention.replayWindow());
            }
        } catch (RuntimeException e) {
            log.warn("Outbox retention run failed: {}", e.getClass().getSimpleName());
        }
        return total;
    }
}

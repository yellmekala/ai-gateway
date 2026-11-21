// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.ops;

import com.explore.aigateway.adapters.persistence.partition.LedgerPartitionMaintenance;
import com.explore.aigateway.api.config.GatewayProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Runs ledger partition maintenance at startup and daily.
 * <p>
 * Every replica runs it; {@code CREATE TABLE IF NOT EXISTS} makes concurrent runs harmless. If the
 * horizon is ever shorter than configured after a run, that is logged at WARN. Phase 10 turns it into
 * an alert; a shrinking horizon is the only early warning before inserts start failing.
 */
@Component
public class PartitionMaintenanceJob {

    private static final Logger log = LoggerFactory.getLogger(PartitionMaintenanceJob.class);

    private final LedgerPartitionMaintenance maintenance;
    private final int monthsAhead;

    public PartitionMaintenanceJob(LedgerPartitionMaintenance maintenance, GatewayProperties properties) {
        this.maintenance = maintenance;
        this.monthsAhead = properties.ledger().partitionMonthsAhead();
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        run();
    }

    @Scheduled(cron = "0 15 2 * * *", zone = "UTC")
    public void daily() {
        run();
    }

    void run() {
        try {
            maintenance.ensureFuturePartitions();
            int horizon = maintenance.horizonMonths();
            if (horizon <= monthsAhead) {
                log.warn("Ledger partition horizon is {} month(s); expected more than {}", horizon, monthsAhead);
            }
        } catch (RuntimeException e) {
            log.error("Ledger partition maintenance failed", e);
        }
    }
}

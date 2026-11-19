// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.ops;

import com.explore.aigateway.api.telemetry.BudgetMetrics;
import com.explore.aigateway.adapters.cache.PgVectorSemanticCache;
import com.explore.aigateway.core.budget.BudgetReconciler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;

/**
 * Runs the budget reconciler on a fixed delay (FLOWS.md flow 9), and drops expired semantic cache
 * entries. Every replica may run it: each repair locks the row it changes and is a no-op when another
 * replica got there first, so concurrent runs are safe, if redundant.
 */
@Component
public class BudgetReconcilerJob {

    private static final Logger log = LoggerFactory.getLogger(BudgetReconcilerJob.class);

    private final BudgetReconciler reconciler;
    private final PgVectorSemanticCache semanticCache;
    private final Clock clock;
    private final BudgetMetrics metrics;

    public BudgetReconcilerJob(BudgetReconciler reconciler, PgVectorSemanticCache semanticCache, Clock clock,
                               BudgetMetrics metrics) {
        this.reconciler = reconciler;
        this.semanticCache = semanticCache;
        this.clock = clock;
        this.metrics = metrics;
    }

    @Scheduled(fixedDelayString = "${gateway.budget.reconcile-interval}",
            initialDelayString = "${gateway.budget.reconcile-interval}")
    public BudgetReconciler.Report run() {
        try {
            BudgetReconciler.Report report = reconciler.run(clock.instant());
            metrics.completed(report);
            int expired = semanticCache.deleteExpired(clock.instant());
            if (report.releasedUnprojected() + report.stranded() + report.unknownSettled() + report.claimsStranded()
                    + report.projectionFailures() + expired > 0) {
                log.info("Reconciler: {}; semantic entries expired: {}", report, expired);
            }
            return report;
        } catch (RuntimeException e) {
            // A failed run is retried on the next tick; nothing it does is lost by waiting.
            metrics.failed();
            log.warn("Reconciler run failed: {}", e.getClass().getSimpleName());
            return null;
        }
    }
}

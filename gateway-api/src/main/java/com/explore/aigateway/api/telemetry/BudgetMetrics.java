// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.telemetry;

import com.explore.aigateway.core.budget.BudgetReconciler;
import com.explore.aigateway.core.budget.BudgetStore;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Budget control as metrics: the reconciler's runs and repairs, how long since it last completed cleanly, and the
 * reservations still holding capacity (FLOWS.md flow 9). No tenant label: the reservation rows hold the detail.
 * <ul>
 *   <li>{@code gateway.budget.reconcile.runs{outcome}}: {@code ok}, {@code partial} (a projection could not be
 *       rebuilt, usually the budget Redis), or {@code failed} (the run threw).</li>
 *   <li>{@code gateway.budget.reconcile.repairs{kind}}: what each run changed, by kind.</li>
 *   <li>{@code gateway.budget.reconcile.last.success.age}: seconds since the last {@code ok} run, computed at scrape
 *       time from a timestamp, so a scrape never runs a query. This is the reconciliation lag.</li>
 *   <li>{@code gateway.budget.reservations.held{state}} and {@code gateway.budget.unknown.oldest.age}: refreshed on a
 *       schedule from {@link BudgetStore#held()}. An unknown outcome holds capacity until its policy window ends
 *       (ADR-12), so a growing count is a provider timing out after the send.</li>
 * </ul>
 */
@Component
public class BudgetMetrics {

    public static final String RUNS = "gateway.budget.reconcile.runs";
    public static final String REPAIRS = "gateway.budget.reconcile.repairs";
    public static final String LAST_SUCCESS_AGE = "gateway.budget.reconcile.last.success.age";
    public static final String HELD = "gateway.budget.reservations.held";
    public static final String OLDEST_UNKNOWN_AGE = "gateway.budget.unknown.oldest.age";

    private final MeterRegistry meters;
    private final BudgetStore store;
    private final Clock clock;
    /** Starts at construction: before the first run, the lag is the time the process has been up. */
    private final AtomicReference<Instant> lastSuccess;
    private final AtomicLong reserved = new AtomicLong();
    private final AtomicLong unknown = new AtomicLong();
    private final AtomicLong oldestUnknownAgeSeconds = new AtomicLong();

    public BudgetMetrics(MeterRegistry meters, BudgetStore store, Clock clock) {
        this.meters = meters;
        this.store = store;
        this.clock = clock;
        this.lastSuccess = new AtomicReference<>(clock.instant());
        Gauge.builder(LAST_SUCCESS_AGE, this, BudgetMetrics::secondsSinceLastSuccess).baseUnit("seconds")
                .description("Seconds since the budget reconciler last completed with every projection rebuilt")
                .register(meters);
        Gauge.builder(HELD, reserved, AtomicLong::get).tag("state", "RESERVED")
                .description("Reservations holding capacity for a call in flight").register(meters);
        Gauge.builder(HELD, unknown, AtomicLong::get).tag("state", "UNKNOWN_OUTCOME")
                .description("Reservations held because the provider may have run the call").register(meters);
        Gauge.builder(OLDEST_UNKNOWN_AGE, oldestUnknownAgeSeconds, AtomicLong::get).baseUnit("seconds")
                .description("Age of the oldest reservation held as an unknown outcome").register(meters);
        for (String outcome : new String[] {"ok", "partial", "failed"}) {
            meters.counter(RUNS, "outcome", outcome);
        }
    }

    public void completed(BudgetReconciler.Report report) {
        boolean clean = report.projectionFailures() == 0;
        meters.counter(RUNS, "outcome", clean ? "ok" : "partial").increment();
        repairs("released_unprojected", report.releasedUnprojected());
        repairs("stranded", report.stranded());
        repairs("unknown_settled", report.unknownSettled());
        repairs("claims_stranded", report.claimsStranded());
        repairs("projections_rebuilt", report.projectionsRebuilt());
        repairs("projection_failures", report.projectionFailures());
        if (clean) {
            lastSuccess.set(clock.instant());
        }
    }

    public void failed() {
        meters.counter(RUNS, "outcome", "failed").increment();
    }

    private void repairs(String kind, int count) {
        if (count > 0) {
            meters.counter(REPAIRS, "kind", kind).increment(count);
        }
    }

    private double secondsSinceLastSuccess() {
        return Math.max(0, Duration.between(lastSuccess.get(), clock.instant()).toSeconds());
    }

    @Scheduled(fixedDelay = 15_000, initialDelay = 5_000)
    public void refresh() {
        try {
            BudgetStore.Held held = store.held();
            reserved.set(held.reserved());
            unknown.set(held.unknownOutcome());
            oldestUnknownAgeSeconds.set(held.oldestUnknownReservedAt()
                    .map(at -> Math.max(0, Duration.between(at, clock.instant()).toSeconds())).orElse(0L));
        } catch (RuntimeException e) {
            // Keep the last values; a stale gauge is better than a gap that reads as zero.
        }
    }
}

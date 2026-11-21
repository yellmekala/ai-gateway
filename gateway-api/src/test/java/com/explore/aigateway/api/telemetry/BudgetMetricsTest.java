// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.telemetry;

import com.explore.aigateway.core.budget.BudgetReconciler;
import com.explore.aigateway.core.budget.BudgetStore;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Phase 10.1. The budget meters are what the reconciliation and unknown-outcome alerts read, so what they report is
 * tested directly: outcomes are counted, the lag resets only on a clean run, and held reservations come from the store.
 */
@DisplayName("Budget and reconciler metrics (10.1)")
class BudgetMetricsTest {

    /** A clock the test moves. */
    private static final class Moving extends Clock {
        private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-11-11T10:00:00Z"));

        void advance(Duration by) {
            now.updateAndGet(i -> i.plus(by));
        }

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now.get();
        }
    }

    private static double gauge(MeterRegistry registry, String name, String... tags) {
        return registry.get(name).tags(tags).gauge().value();
    }

    private static double runs(MeterRegistry registry, String outcome) {
        return registry.get(BudgetMetrics.RUNS).tag("outcome", outcome).counter().count();
    }

    @Test
    @DisplayName("runs are counted by outcome, all three outcomes exist from the start, and repairs are counted by kind")
    void runsAndRepairs() {
        MeterRegistry registry = new SimpleMeterRegistry();
        BudgetMetrics metrics = new BudgetMetrics(registry, mock(BudgetStore.class), new Moving());
        assertEquals(0, runs(registry, "ok"));
        assertEquals(0, runs(registry, "partial"));
        assertEquals(0, runs(registry, "failed"), "a run that never failed still has a series, so an alert can read it");

        metrics.completed(new BudgetReconciler.Report(1, 2, 3, 0, 5, 0));
        metrics.completed(new BudgetReconciler.Report(0, 0, 0, 0, 0, 2));
        metrics.failed();

        assertEquals(1, runs(registry, "ok"));
        assertEquals(1, runs(registry, "partial"), "a projection that could not be rebuilt is a partial run");
        assertEquals(1, runs(registry, "failed"));
        assertEquals(2, registry.get(BudgetMetrics.REPAIRS).tag("kind", "stranded").counter().count());
        assertEquals(3, registry.get(BudgetMetrics.REPAIRS).tag("kind", "unknown_settled").counter().count());
        assertEquals(2, registry.get(BudgetMetrics.REPAIRS).tag("kind", "projection_failures").counter().count());
    }

    @Test
    @DisplayName("the lag grows with time, resets only on a clean run, and a partial run does not reset it")
    void lag() {
        Moving clock = new Moving();
        MeterRegistry registry = new SimpleMeterRegistry();
        BudgetMetrics metrics = new BudgetMetrics(registry, mock(BudgetStore.class), clock);

        clock.advance(Duration.ofMinutes(10));
        assertEquals(600, gauge(registry, BudgetMetrics.LAST_SUCCESS_AGE), 0.5);

        metrics.completed(new BudgetReconciler.Report(0, 0, 0, 0, 0, 1));
        assertEquals(600, gauge(registry, BudgetMetrics.LAST_SUCCESS_AGE), 0.5, "a partial run is not a success");

        metrics.completed(new BudgetReconciler.Report(0, 0, 0, 0, 0, 0));
        assertEquals(0, gauge(registry, BudgetMetrics.LAST_SUCCESS_AGE), 0.5);

        metrics.failed();
        clock.advance(Duration.ofSeconds(90));
        assertEquals(90, gauge(registry, BudgetMetrics.LAST_SUCCESS_AGE), 0.5, "a failed run is not a success");
    }

    @Test
    @DisplayName("held reservations and the oldest unknown outcome come from the store, and a store error keeps the last values")
    void held() {
        Moving clock = new Moving();
        MeterRegistry registry = new SimpleMeterRegistry();
        BudgetStore store = mock(BudgetStore.class);
        BudgetMetrics metrics = new BudgetMetrics(registry, store, clock);

        when(store.held()).thenReturn(new BudgetStore.Held(4, 2, Optional.of(clock.instant().minusSeconds(3600))));
        metrics.refresh();
        assertEquals(4, gauge(registry, BudgetMetrics.HELD, "state", "RESERVED"));
        assertEquals(2, gauge(registry, BudgetMetrics.HELD, "state", "UNKNOWN_OUTCOME"));
        assertEquals(3600, gauge(registry, BudgetMetrics.OLDEST_UNKNOWN_AGE), 0.5);

        when(store.held()).thenThrow(new IllegalStateException("database down"));
        metrics.refresh();
        assertEquals(2, gauge(registry, BudgetMetrics.HELD, "state", "UNKNOWN_OUTCOME"),
                "a stale value is better than a gap that reads as zero");

        org.mockito.Mockito.doReturn(new BudgetStore.Held(0, 0, Optional.empty())).when(store).held();
        metrics.refresh();
        assertEquals(0, gauge(registry, BudgetMetrics.OLDEST_UNKNOWN_AGE), "nothing unknown, no age");
    }
}

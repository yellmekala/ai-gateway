// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.budget;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Plan 4.4: availability = limit − settled − active reservations, and the gate built on it. */
@DisplayName("Budget arithmetic and gate (plan 4.4)")
class BudgetArithmeticTest {

    private static final Instant NOW = Instant.parse("2026-11-09T10:15:30Z");

    private static BudgetLimit limit(Long tokens, String cost, Enforcement enforcement) {
        return new BudgetLimit("t1", tokens, cost == null ? null : new BigDecimal(cost), 86_400, enforcement, "ops",
                NOW);
    }

    private static BudgetUsage usage(long settled, String settledCost, long reserved, String reservedCost) {
        return new BudgetUsage(settled, new BigDecimal(settledCost), reserved, new BigDecimal(reservedCost), 1);
    }

    @Nested
    @DisplayName("arithmetic")
    class Arithmetic {

        @Test
        @DisplayName("available subtracts both settled usage and active reservations")
        void availableSubtractsBoth() {
            var a = BudgetArithmetic.available(limit(1000L, "5.00", Enforcement.HARD_STOP),
                    usage(300, "1.25", 200, "0.50"));
            assertEquals(500L, a.tokens());
            assertEquals(0, new BigDecimal("3.25").compareTo(a.costUsd()));
        }

        @Test
        @DisplayName("an axis without a limit is unlimited, not zero")
        void nullAxisIsUnlimited() {
            var a = BudgetArithmetic.available(limit(null, "1.00", Enforcement.HARD_STOP),
                    usage(1_000_000, "0.10", 0, "0"));
            assertNull(a.tokens());
            assertTrue(a.covers(10_000_000, new BigDecimal("0.50")));
            assertFalse(a.covers(1, new BigDecimal("0.95")));
        }

        @Test
        @DisplayName("exhausted at exactly zero on either axis; an overrun stays negative and visible")
        void exhaustion() {
            BudgetLimit l = limit(1000L, "1.00", Enforcement.HARD_STOP);
            assertTrue(BudgetArithmetic.available(l, usage(600, "0.10", 400, "0")).exhausted());
            assertTrue(BudgetArithmetic.available(l, usage(0, "1.00", 0, "0")).exhausted());
            assertEquals(-50L, BudgetArithmetic.available(l, usage(1050, "0", 0, "0")).tokens());
            assertFalse(BudgetArithmetic.eligible(l, usage(1000, "0", 0, "0")));
        }

        @Test
        @DisplayName("admission needs room for the whole estimate; ALERT_ONLY always admits")
        void admission() {
            BudgetLimit hard = limit(1000L, null, Enforcement.HARD_STOP);
            assertTrue(BudgetArithmetic.admits(hard, usage(500, "0", 0, "0"), 500, BigDecimal.ZERO));
            assertFalse(BudgetArithmetic.admits(hard, usage(500, "0", 0, "0"), 501, BigDecimal.ZERO));
            BudgetLimit alert = limit(1000L, null, Enforcement.ALERT_ONLY);
            assertTrue(BudgetArithmetic.admits(alert, usage(5000, "0", 0, "0"), 501, BigDecimal.ZERO));
            assertTrue(BudgetArithmetic.eligible(alert, usage(5000, "0", 0, "0")));
        }

        @Test
        @DisplayName("windows are epoch-aligned, so every replica agrees on the reset time")
        void windows() {
            BudgetWindow day = BudgetWindow.containing(NOW, 86_400);
            assertEquals(Instant.parse("2026-11-09T00:00:00Z"), day.start());
            assertEquals(Instant.parse("2026-11-10T00:00:00Z"), day.end());
            assertEquals(Instant.parse("2026-11-09T10:00:00Z"), BudgetWindow.containing(NOW, 3600).start());
        }

        @Test
        @DisplayName("a limit that limits nothing, or a negative one, is rejected")
        void invalidLimits() {
            assertThrows(IllegalArgumentException.class, () -> limit(null, null, Enforcement.HARD_STOP));
            assertThrows(IllegalArgumentException.class, () -> limit(-1L, null, Enforcement.HARD_STOP));
        }
    }

    @Nested
    @DisplayName("gate")
    class Gate {

        final MemoryStore store = new MemoryStore();
        final MemoryProjection projection = new MemoryProjection();
        final BudgetGate gate = new BudgetGate(store, projection, limit(1000L, null, Enforcement.HARD_STOP),
                Duration.ofMinutes(5));

        @Test
        @DisplayName("a tenant without its own limit gets the configured default, never unlimited")
        void defaultLimitApplies() {
            assertEquals(1000L, gate.limitFor("new-tenant").tokenLimit());
            assertEquals("new-tenant", gate.limitFor("new-tenant").tenantId());
        }

        @Test
        @DisplayName("reserve commits, projects, and only then reports admitted")
        void reserveThenProject() {
            var admission = gate.admit("t1", "k1", "m", 400, BigDecimal.ZERO, NOW);
            Reservation r = assertInstanceOf(BudgetGate.Admission.Admitted.class, admission).reservation();
            assertTrue(store.projected.contains(r.id()));
            assertEquals(400L, projection.snapshots.get("t1").usage().reservedTokens());
        }

        @Test
        @DisplayName("a projection failure after commit is GOVERNANCE_UNAVAILABLE and names the reservation")
        void projectionFailureFailsClosed() {
            projection.down = true;
            var e = assertThrows(GovernanceUnavailableException.class,
                    () -> gate.admit("t1", "k1", "m", 400, BigDecimal.ZERO, NOW));
            assertEquals(1, store.reservations.size(), "the reservation committed");
            assertEquals(store.reservations.keySet().iterator().next(), e.reservationId());
            assertTrue(store.projected.isEmpty(), "left unprojected for the reconciler to release");
        }

        @Test
        @DisplayName("eligibility reads the projection, rebuilds it when missing, and fails closed when Redis is down")
        void eligibility() {
            assertInstanceOf(BudgetGate.Eligibility.Eligible.class, gate.eligibility("t1", NOW));
            assertTrue(projection.snapshots.containsKey("t1"), "rebuilt from Postgres on first read");
            store.settledTokens = 1000;
            projection.snapshots.clear();
            var blocked = assertInstanceOf(BudgetGate.Eligibility.Blocked.class, gate.eligibility("t1", NOW));
            assertEquals(Instant.parse("2026-11-10T00:00:00Z"), blocked.resetsAt());
            projection.down = true;
            assertThrows(GovernanceUnavailableException.class, () -> gate.eligibility("t1", NOW));
        }

        @Test
        @DisplayName("an estimate larger than what is left is refused with the reset time")
        void admissionDenied() {
            var blocked = assertInstanceOf(BudgetGate.Admission.Blocked.class,
                    gate.admit("t1", "k1", "m", 1001, BigDecimal.ZERO, NOW));
            assertEquals(Instant.parse("2026-11-10T00:00:00Z"), blocked.resetsAt());
            assertTrue(store.reservations.isEmpty());
        }
    }

    /** Single-threaded stand-in; the locking itself is proven against Postgres in the ITs. */
    static final class MemoryStore implements BudgetStore {
        final Map<UUID, Reservation> reservations = new HashMap<>();
        final List<UUID> projected = new ArrayList<>();
        long settledTokens;
        long reservedTokens;
        long version;

        @Override
        public Optional<BudgetLimit> findLimit(String tenantId) {
            return Optional.empty();
        }

        @Override
        public void upsertLimit(BudgetLimit limit) {
        }

        @Override
        public BudgetUsage usage(String tenantId, Instant windowStart) {
            return new BudgetUsage(settledTokens, BigDecimal.ZERO, reservedTokens, BigDecimal.ZERO, version);
        }

        @Override
        public ReserveOutcome reserve(ReservationRequest request, BudgetLimit limit, BudgetWindow window) {
            BudgetUsage current = usage(request.tenantId(), window.start());
            if (!BudgetArithmetic.admits(limit, current, request.tokens(), request.costUsd())) {
                return new ReserveOutcome.Denied(BudgetArithmetic.available(limit, current));
            }
            reservedTokens += request.tokens();
            version++;
            Reservation r = new Reservation(UUID.randomUUID(), request.tenantId(), window.start(),
                    request.idempotencyKey(), request.modelKey(), request.tokens(), request.costUsd(),
                    ReservationState.RESERVED, false, request.at(), request.expiresAt());
            reservations.put(r.id(), r);
            return new ReserveOutcome.Reserved(r, usage(request.tenantId(), window.start()));
        }

        @Override
        public void markProjected(UUID reservationId) {
            projected.add(reservationId);
        }

        @Override
        public BudgetUsage settle(UUID id, long tokens, BigDecimal cost, UUID ledgerId, Instant at) {
            reservedTokens -= reservations.get(id).estimatedTokens();
            settledTokens += tokens;
            version++;
            return usage("t1", at);
        }

        @Override
        public BudgetUsage release(UUID id, ReservationState to, Instant at) {
            reservedTokens -= reservations.get(id).estimatedTokens();
            version++;
            return usage("t1", at);
        }

        @Override
        public void holdUnknown(UUID reservationId, UUID ledgerId) {
        }

        @Override
        public Optional<Reservation> find(UUID reservationId) {
            return Optional.ofNullable(reservations.get(reservationId));
        }

        @Override
        public List<Reservation> findUnprojected(Instant reservedBefore) {
            return List.of();
        }

        @Override
        public List<Reservation> findExpired(Instant now) {
            return List.of();
        }

        @Override
        public List<Reservation> findUnknownReservedBefore(Instant reservedBefore) {
            return List.of();
        }

        @Override
        public List<String> tenantsActiveSince(Instant since) {
            return List.of();
        }

        @Override
        public Held held() {
            return new Held(0, 0, Optional.empty());
        }
    }

    static final class MemoryProjection implements BudgetProjection {
        final Map<String, BudgetSnapshot> snapshots = new HashMap<>();
        boolean down;

        @Override
        public Optional<BudgetSnapshot> read(String tenantId) {
            check();
            return Optional.ofNullable(snapshots.get(tenantId));
        }

        @Override
        public boolean write(BudgetSnapshot snapshot) {
            check();
            snapshots.put(snapshot.limit().tenantId(), snapshot);
            return true;
        }

        @Override
        public void invalidate(String tenantId) {
            check();
            snapshots.remove(tenantId);
        }

        @Override
        public boolean reachable() {
            return !down;
        }

        private void check() {
            if (down) {
                throw new ProjectionUnavailableException("down", null);
            }
        }
    }
}

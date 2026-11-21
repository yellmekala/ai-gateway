// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.budget;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The authoritative budget state in Postgres (ADR-11).
 * <p>
 * {@link #reserve} runs in its own transaction and takes the window row with {@code FOR UPDATE}:
 * read, check and write under one lock, then commit before anything else happens. The settle,
 * release and hold methods join the caller's transaction, so a settlement commits together with its
 * ledger row. Mutating methods return the window balance after the change, for the projection.
 */
public interface BudgetStore {

    Optional<BudgetLimit> findLimit(String tenantId);

    void upsertLimit(BudgetLimit limit);

    BudgetUsage usage(String tenantId, Instant windowStart);

    sealed interface ReserveOutcome {
        record Reserved(Reservation reservation, BudgetUsage usageAfter) implements ReserveOutcome {
        }

        record Denied(BudgetArithmetic.Availability available) implements ReserveOutcome {
        }
    }

    ReserveOutcome reserve(ReservationRequest request, BudgetLimit limit, BudgetWindow window);

    void markProjected(UUID reservationId);

    /** Moves the estimate out of reserved and the actual into settled. */
    BudgetUsage settle(UUID reservationId, long actualTokens, BigDecimal actualCostUsd, UUID ledgerId, Instant at);

    /** Gives the held capacity back; {@code to} is RELEASED or EXPIRED. */
    BudgetUsage release(UUID reservationId, ReservationState to, Instant at);

    /** Keeps the capacity held: nobody knows whether the provider ran the call (ADR-12). */
    void holdUnknown(UUID reservationId, UUID ledgerId);

    Optional<Reservation> find(UUID reservationId);

    List<Reservation> findUnprojected(Instant reservedBefore);

    List<Reservation> findExpired(Instant now);

    List<Reservation> findUnknownReservedBefore(Instant reservedBefore);

    /** Tenants with window usage or a limit change since {@code since}: the projections worth rebuilding. */
    List<String> tenantsActiveSince(Instant since);

    /**
     * Reservations still holding capacity, across all tenants, for the operations gauges (Phase 10): how many are
     * reserved for a call in flight, how many are held as unknown outcomes, and when the oldest unknown was reserved.
     * Counts and a time only; the per-tenant detail stays in the table.
     */
    record Held(long reserved, long unknownOutcome, Optional<Instant> oldestUnknownReservedAt) {

        public Held {
            Objects.requireNonNull(oldestUnknownReservedAt, "oldestUnknownReservedAt");
        }
    }

    Held held();
}

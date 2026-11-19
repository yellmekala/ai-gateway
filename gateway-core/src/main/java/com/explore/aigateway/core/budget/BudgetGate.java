// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.budget;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * The budget control, in the order the design fixes (FLOWS.md flows 1 to 3):
 * <ol>
 *   <li>{@link #eligibility}: before the cache, may this tenant spend at all in this window? Read
 *       from the Redis projection; rebuilt from Postgres when missing or from an old window.</li>
 *   <li>{@link #admit}: after a cache miss and immediately before the provider call. Postgres
 *       {@code FOR UPDATE}, commit, then a synchronous projection to Redis. Only when the projection
 *       lands may the provider be called.</li>
 *   <li>{@link #projectQuietly}: after settlement or release commits. Best effort; a miss leaves the
 *       projection over-reporting reserved capacity, which is the safe direction, until the
 *       reconciler rebuilds it.</li>
 * </ol>
 * This is a recoverable dual write, not one transaction across two stores (ADR-16). Redis
 * unreachable means {@link GovernanceUnavailableException}: budget fails closed (ADR-3).
 */
public final class BudgetGate {

    public sealed interface Eligibility {
        BudgetSnapshot snapshot();

        record Eligible(BudgetSnapshot snapshot) implements Eligibility {
        }

        record Blocked(BudgetSnapshot snapshot) implements Eligibility {
            public Instant resetsAt() {
                return snapshot.window().end();
            }
        }
    }

    public sealed interface Admission {
        record Admitted(Reservation reservation) implements Admission {
        }

        record Blocked(Instant resetsAt, BudgetArithmetic.Availability available) implements Admission {
        }
    }

    private final BudgetStore store;
    private final BudgetProjection projection;
    private final BudgetLimit defaultLimit;
    private final Duration reservationTtl;

    public BudgetGate(BudgetStore store, BudgetProjection projection, BudgetLimit defaultLimit,
                      Duration reservationTtl) {
        this.store = Objects.requireNonNull(store, "store");
        this.projection = Objects.requireNonNull(projection, "projection");
        this.defaultLimit = Objects.requireNonNull(defaultLimit, "defaultLimit");
        this.reservationTtl = Objects.requireNonNull(reservationTtl, "reservationTtl");
    }

    /** The tenant's own limit, or the configured default. A tenant is never unlimited by omission. */
    public BudgetLimit limitFor(String tenantId) {
        return store.findLimit(tenantId).orElseGet(() -> defaultLimit.forTenant(tenantId));
    }

    public Eligibility eligibility(String tenantId, Instant now) {
        BudgetSnapshot snapshot;
        try {
            Optional<BudgetSnapshot> projected = projection.read(tenantId);
            snapshot = projected.isPresent() && contains(projected.get().window(), now)
                    ? projected.get()
                    : rebuild(tenantId, now);
        } catch (ProjectionUnavailableException e) {
            throw new GovernanceUnavailableException("budget projection unreachable", null, e);
        }
        return BudgetArithmetic.eligible(snapshot.limit(), snapshot.usage())
                ? new Eligibility.Eligible(snapshot)
                : new Eligibility.Blocked(snapshot);
    }

    public Admission admit(String tenantId, String idempotencyKey, String modelKey, long tokens,
                           BigDecimal costUsd, Instant now) {
        BudgetLimit limit = limitFor(tenantId);
        BudgetWindow window = BudgetWindow.containing(now, limit.windowSeconds());
        ReservationRequest request = new ReservationRequest(tenantId, idempotencyKey, modelKey, tokens, costUsd, now,
                now.plus(reservationTtl));
        return switch (store.reserve(request, limit, window)) {
            case BudgetStore.ReserveOutcome.Denied denied -> new Admission.Blocked(window.end(), denied.available());
            case BudgetStore.ReserveOutcome.Reserved reserved -> {
                try {
                    projection.write(new BudgetSnapshot(limit, window, reserved.usageAfter()));
                } catch (ProjectionUnavailableException e) {
                    // Committed in Postgres, not visible to other replicas. Do not spend against it.
                    throw new GovernanceUnavailableException("reservation committed but its projection failed",
                            reserved.reservation().id(), e);
                }
                store.markProjected(reserved.reservation().id());
                yield new Admission.Admitted(reserved.reservation());
            }
        };
    }

    /** Projects a balance after settlement or release. False when Redis missed it; the reconciler repairs. */
    public boolean projectQuietly(String tenantId, Instant windowStart, BudgetUsage usageAfter) {
        BudgetLimit limit = limitFor(tenantId);
        try {
            projection.write(new BudgetSnapshot(limit, BudgetWindow.containing(windowStart, limit.windowSeconds()),
                    usageAfter));
            return true;
        } catch (ProjectionUnavailableException e) {
            return false;
        }
    }

    /** Rebuilds the tenant's projection from the authoritative rows. */
    public BudgetSnapshot rebuild(String tenantId, Instant now) {
        BudgetLimit limit = limitFor(tenantId);
        BudgetWindow window = BudgetWindow.containing(now, limit.windowSeconds());
        BudgetSnapshot snapshot = new BudgetSnapshot(limit, window, store.usage(tenantId, window.start()));
        projection.write(snapshot);
        return snapshot;
    }

    /**
     * Saves a limit in Postgres, and only that. Call it inside the transaction that also audits the
     * change, then call {@link #rebuild} after the commit: refreshing Redis inside the transaction would
     * roll a durable change back because a cache was unreachable. If the refresh fails, the saved limit
     * still reaches Redis, because a snapshot carrying a later limit change replaces an older one, and
     * the reconciler rebuilds every tenant whose limit changed recently.
     */
    public void changeLimit(BudgetLimit limit) {
        store.upsertLimit(limit);
    }

    private static boolean contains(BudgetWindow window, Instant now) {
        return !now.isBefore(window.start()) && now.isBefore(window.end());
    }
}

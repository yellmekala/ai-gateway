// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.budget;

import java.util.Optional;

/**
 * The fast admission view in Redis: one snapshot per tenant, for the current window. It is a
 * projection of {@link BudgetStore}, repaired by the reconciler, never the source of truth (ADR-11).
 * <p>
 * No transaction spans it and Postgres (ADR-16). A write is applied only if it is newer than what
 * Redis holds (a later window, or the same window at a higher version), so replicas projecting out
 * of order cannot move it backwards.
 * <p>
 * {@link #read}, {@link #write} and {@link #invalidate} throw {@link ProjectionUnavailableException}
 * when Redis cannot be reached. Budget fails closed on that (ADR-3).
 */
public interface BudgetProjection {

    Optional<BudgetSnapshot> read(String tenantId);

    /** @return true if applied, false if Redis already held this snapshot or a newer one. */
    boolean write(BudgetSnapshot snapshot);

    /** Drops the tenant's snapshot, so the next read rebuilds it from Postgres. */
    void invalidate(String tenantId);

    /** Whether the projection store answers, for readiness. Never throws. */
    boolean reachable();
}

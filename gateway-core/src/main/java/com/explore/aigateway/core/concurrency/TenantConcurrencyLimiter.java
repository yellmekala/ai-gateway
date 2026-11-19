// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.concurrency;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Semaphore;

/**
 * Caps how many provider calls one tenant can have in flight on this replica. A tenant that floods
 * the gateway exhausts its own permits, not the shared bulkheads every other tenant depends on.
 * <p>
 * Per replica, deliberately: a cluster-wide cap would need a shared counter on the hot path, and
 * per-tenant rate limiting (Phase 5) covers the cluster view. Never blocks; a refusal is immediate.
 */
public final class TenantConcurrencyLimiter {

    /** Held for the duration of one call. Closing it twice is harmless. */
    public static final class Permit implements AutoCloseable {
        private final Semaphore semaphore;
        private boolean released;

        private Permit(Semaphore semaphore) {
            this.semaphore = semaphore;
        }

        @Override
        public synchronized void close() {
            if (!released) {
                released = true;
                semaphore.release();
            }
        }
    }

    private final int maxPerTenant;
    private final ConcurrentMap<String, Semaphore> permits = new ConcurrentHashMap<>();

    public TenantConcurrencyLimiter(int maxPerTenant) {
        if (maxPerTenant < 1) {
            throw new IllegalArgumentException("maxPerTenant must be at least 1");
        }
        this.maxPerTenant = maxPerTenant;
    }

    public Optional<Permit> tryAcquire(String tenantId) {
        Semaphore semaphore = permits.computeIfAbsent(tenantId, t -> new Semaphore(maxPerTenant));
        return semaphore.tryAcquire() ? Optional.of(new Permit(semaphore)) : Optional.empty();
    }

    public int maxPerTenant() {
        return maxPerTenant;
    }
}

// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.ratelimit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("Per-tenant rate limiting (plan 5.7)")
class TenantRateLimiterTest {

    private static final long SECOND = 1_000_000_000L;

    private final AtomicLong now = new AtomicLong(0);

    private TenantRateLimiter limiter(double rate, int burst, Map<String, TenantRateLimiter.Limit> overrides) {
        return new TenantRateLimiter(new TenantRateLimiter.Limit(rate, burst), overrides, now::get);
    }

    @Test
    @DisplayName("a burst is allowed, then calls are refused with a wait that is at least one second")
    void burstThenRefusal() {
        TenantRateLimiter l = limiter(1, 3, Map.of());
        for (int i = 0; i < 3; i++) {
            assertTrue(l.tryAcquire("a").allowed());
        }
        TenantRateLimiter.Decision refused = l.tryAcquire("a");
        assertFalse(refused.allowed());
        assertTrue(refused.retryAfterSeconds() >= 1);
    }

    @Test
    @DisplayName("tokens come back over time, up to the burst and no further")
    void refillsToTheBurst() {
        TenantRateLimiter l = limiter(2, 4, Map.of());
        for (int i = 0; i < 4; i++) {
            l.tryAcquire("a");
        }
        assertFalse(l.tryAcquire("a").allowed());
        now.addAndGet(SECOND);
        assertTrue(l.tryAcquire("a").allowed());
        assertTrue(l.tryAcquire("a").allowed());
        assertFalse(l.tryAcquire("a").allowed(), "one second at 2 per second gives exactly 2");
        now.addAndGet(100 * SECOND);
        for (int i = 0; i < 4; i++) {
            assertTrue(l.tryAcquire("a").allowed());
        }
        assertFalse(l.tryAcquire("a").allowed(), "a long idle never banks more than the burst");
    }

    @Test
    @DisplayName("tenants are independent: one tenant's flood does not slow another")
    void tenantsAreIndependent() {
        TenantRateLimiter l = limiter(1, 1, Map.of());
        assertTrue(l.tryAcquire("noisy").allowed());
        assertFalse(l.tryAcquire("noisy").allowed());
        assertTrue(l.tryAcquire("quiet").allowed());
    }

    @Test
    @DisplayName("a per-tenant limit overrides the default for that tenant only")
    void perTenantOverride() {
        TenantRateLimiter l = limiter(1, 1, Map.of("big", new TenantRateLimiter.Limit(1, 5)));
        for (int i = 0; i < 5; i++) {
            assertTrue(l.tryAcquire("big").allowed());
        }
        assertFalse(l.tryAcquire("big").allowed());
        assertTrue(l.tryAcquire("small").allowed());
        assertFalse(l.tryAcquire("small").allowed());
    }

    @Test
    @DisplayName("the wait reflects the rate: a slow tenant is told to wait longer")
    void retryAfterReflectsRate() {
        TenantRateLimiter slow = limiter(0.1, 1, Map.of());
        slow.tryAcquire("a");
        assertEquals(10, slow.tryAcquire("a").retryAfterSeconds());
    }

    @Test
    @DisplayName("a nonsense limit is refused when it is built")
    void invalidLimit() {
        assertThrows(IllegalArgumentException.class, () -> new TenantRateLimiter.Limit(0, 1));
        assertThrows(IllegalArgumentException.class, () -> new TenantRateLimiter.Limit(1, 0));
    }

    @Test
    @DisplayName("concurrent callers never get more than the burst in total")
    void concurrentCallersRespectTheBurst() throws Exception {
        TenantRateLimiter l = limiter(1, 50, Map.of());
        java.util.concurrent.atomic.AtomicInteger allowed = new java.util.concurrent.atomic.AtomicInteger();
        Thread[] threads = new Thread[8];
        for (int t = 0; t < threads.length; t++) {
            threads[t] = new Thread(() -> {
                for (int i = 0; i < 50; i++) {
                    if (l.tryAcquire("a").allowed()) {
                        allowed.incrementAndGet();
                    }
                }
            });
            threads[t].start();
        }
        for (Thread t : threads) {
            t.join();
        }
        assertEquals(50, allowed.get());
    }
}

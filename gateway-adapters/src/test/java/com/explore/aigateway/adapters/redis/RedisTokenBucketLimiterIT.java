// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.redis;

import com.explore.aigateway.adapters.support.AbstractIT;
import com.explore.aigateway.core.ratelimit.TenantRateLimiter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 13.5 (ADR-21). Three limiter instances stand for three gateway replicas: each has its own connection and its
 * own local bucket, and all share one Redis. A tenant's total across the three must stay within its limit, and with
 * Redis unreachable each falls back to its local bucket and counts the fallback.
 */
@DisplayName("Shared Redis rate limiter (plan 13.5, ADR-21)")
class RedisTokenBucketLimiterIT extends AbstractIT {

    private static final Duration TIMEOUT = Duration.ofMillis(500);
    private static final TenantRateLimiter.Limit LIMIT = new TenantRateLimiter.Limit(0.01, 10);

    private static String url() {
        return "redis://" + redisHost() + ":" + redisPort();
    }

    private static RedisTokenBucketLimiter replica(String uri, AtomicInteger fallbacks) {
        TenantRateLimiter local = new TenantRateLimiter(LIMIT, Map.of(), System::nanoTime);
        return new RedisTokenBucketLimiter(new RedisConnector(uri, TIMEOUT), LIMIT, Map.of(), local,
                fallbacks::incrementAndGet);
    }

    @Test
    @DisplayName("three replicas on one Redis admit a tenant's burst once, not three times")
    void totalAcrossReplicasStaysWithinTheLimit() throws Exception {
        AtomicInteger fallbacks = new AtomicInteger();
        List<RedisTokenBucketLimiter> replicas = List.of(replica(url(), fallbacks), replica(url(), fallbacks),
                replica(url(), fallbacks));
        String tenant = "tenant-shared-" + UUID.randomUUID();
        int perReplica = 20;
        AtomicInteger allowed = new AtomicInteger();
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(replicas.size());
        List<Future<?>> done = new ArrayList<>();
        for (RedisTokenBucketLimiter r : replicas) {
            done.add(pool.submit(() -> {
                go.await();
                for (int i = 0; i < perReplica; i++) {
                    if (r.tryAcquire(tenant).allowed()) {
                        allowed.incrementAndGet();
                    }
                }
                return null;
            }));
        }
        go.countDown();
        for (Future<?> f : done) {
            f.get();
        }
        pool.shutdownNow();

        assertEquals(0, fallbacks.get(), "Redis answered every decision");
        // Burst of 10 plus at most a token or two refilled at 0.01 per second during the run.
        assertTrue(allowed.get() >= 10 && allowed.get() <= 11,
                "60 attempts across 3 replicas against a burst of 10 admitted " + allowed.get());
    }

    @Test
    @DisplayName("a refusal carries a Retry-After, and one tenant's refusal does not touch another")
    void refusalAndIsolation() {
        AtomicInteger fallbacks = new AtomicInteger();
        RedisTokenBucketLimiter r = replica(url(), fallbacks);
        String a = "tenant-a-" + UUID.randomUUID();
        String b = "tenant-b-" + UUID.randomUUID();
        for (int i = 0; i < 10; i++) {
            assertTrue(r.tryAcquire(a).allowed());
        }
        TenantRateLimiter.Decision refused = r.tryAcquire(a);
        assertFalse(refused.allowed());
        assertTrue(refused.retryAfterSeconds() >= 1, "at 0.01 per second the wait is long: " + refused);
        assertTrue(r.tryAcquire(b).allowed(), "tenant b has its own bucket");
        assertEquals(0, fallbacks.get());
    }

    @Test
    @DisplayName("with Redis unreachable the local bucket decides and each fallback is counted (ADR-21)")
    void fallsBackToTheLocalBucket() {
        AtomicInteger fallbacks = new AtomicInteger();
        RedisTokenBucketLimiter r = replica("redis://127.0.0.1:1", fallbacks);
        String tenant = "tenant-down-" + UUID.randomUUID();
        int allowed = 0;
        for (int i = 0; i < 15; i++) {
            if (r.tryAcquire(tenant).allowed()) {
                allowed++;
            }
        }
        assertEquals(10, allowed, "the local burst of 10 is enforced, so the tenant is limited, not blocked or unlimited");
        assertEquals(15, fallbacks.get());
        assertEquals(15, r.fallbackCount());
    }
}

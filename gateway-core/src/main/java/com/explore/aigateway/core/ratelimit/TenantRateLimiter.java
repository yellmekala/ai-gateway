// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.ratelimit;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * A token bucket per tenant, kept per replica. It limits request rate and is independent of the
 * budget: a tenant can be fast and cheap, or slow and expensive, and each limit answers a different
 * question (protect the gateway and the provider quota, versus protect the money).
 * <p>
 * Per replica, so with N replicas a tenant can reach about N times its rate. A shared limiter would
 * need Redis in the request path; that trade is recorded in the design, not hidden.
 */
public final class TenantRateLimiter implements RateLimiterPort {

    public record Limit(double permitsPerSecond, int burst) {

        public Limit {
            if (permitsPerSecond <= 0 || burst < 1) {
                throw new IllegalArgumentException("need a positive rate and a burst of at least 1");
            }
        }
    }

    public record Decision(boolean allowed, long retryAfterSeconds) {
    }

    private static final class Bucket {
        double tokens;
        long lastNanos;

        Bucket(double tokens, long lastNanos) {
            this.tokens = tokens;
            this.lastNanos = lastNanos;
        }
    }

    private final Limit defaults;
    private final Map<String, Limit> perTenant;
    private final LongSupplier nanoClock;
    private final Map<String, Bucket> buckets = new ConcurrentHashMap<>();

    public TenantRateLimiter(Limit defaults, Map<String, Limit> perTenant, LongSupplier nanoClock) {
        this.defaults = defaults;
        this.perTenant = perTenant == null ? Map.of() : Map.copyOf(perTenant);
        this.nanoClock = nanoClock;
    }

    @Override
    public Decision tryAcquire(String tenantId) {
        Limit limit = perTenant.getOrDefault(tenantId, defaults);
        long now = nanoClock.getAsLong();
        Bucket bucket = buckets.computeIfAbsent(tenantId, t -> new Bucket(limit.burst(), now));
        synchronized (bucket) {
            double refill = (now - bucket.lastNanos) / 1_000_000_000.0 * limit.permitsPerSecond();
            bucket.tokens = Math.min(limit.burst(), bucket.tokens + Math.max(0, refill));
            bucket.lastNanos = now;
            if (bucket.tokens >= 1.0) {
                bucket.tokens -= 1.0;
                return new Decision(true, 0);
            }
            double missing = 1.0 - bucket.tokens;
            return new Decision(false, Math.max(1, (long) Math.ceil(missing / limit.permitsPerSecond())));
        }
    }
}

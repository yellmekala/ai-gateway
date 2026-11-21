// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.redis;

import com.explore.aigateway.core.ratelimit.RateLimiterPort;
import com.explore.aigateway.core.ratelimit.TenantRateLimiter;
import io.lettuce.core.RedisException;
import io.lettuce.core.ScriptOutputType;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A token bucket per tenant held in Redis, so N replicas share one rate (plan 13.5, ADR-21).
 * <ul>
 *   <li>One Lua script reads, refills, takes a token and writes in a single step inside Redis, using the Redis
 *       server's clock so replica clock skew cannot change the rate. The atomicity is within Redis only.</li>
 *   <li>If Redis cannot answer, the request is judged by the local per-replica bucket and the fallback is counted.
 *       Rate limiting protects capacity and spends no money, so it fails to a weaker limit, not to a refusal
 *       (the budget does the opposite, ADR-3). During an outage a tenant can again reach about N times its rate.</li>
 *   <li>Intended for the cache Redis, which is already on the fail-open side; the budget Redis is not loaded with it.</li>
 * </ul>
 */
public final class RedisTokenBucketLimiter implements RateLimiterPort {

    /** KEYS[1] bucket; ARGV: rate per second, burst. Returns {allowed (1/0), retry-after seconds}. */
    static final String SCRIPT = """
            local t = redis.call('TIME')
            local now = tonumber(t[1]) * 1000000 + tonumber(t[2])
            local rate = tonumber(ARGV[1])
            local burst = tonumber(ARGV[2])
            local b = redis.call('HMGET', KEYS[1], 'tokens', 'ts')
            local tokens = tonumber(b[1])
            local ts = tonumber(b[2])
            if tokens == nil then
              tokens = burst
              ts = now
            end
            tokens = math.min(burst, tokens + math.max(0, now - ts) / 1000000 * rate)
            local allowed = 0
            local retry = 0
            if tokens >= 1 then
              tokens = tokens - 1
              allowed = 1
            else
              retry = math.max(1, math.ceil((1 - tokens) / rate))
            end
            redis.call('HSET', KEYS[1], 'tokens', tostring(tokens), 'ts', tostring(now))
            redis.call('EXPIRE', KEYS[1], math.max(60, math.ceil(burst / rate) * 2))
            return {allowed, retry}
            """;

    private final RedisConnector redis;
    private final TenantRateLimiter.Limit defaults;
    private final Map<String, TenantRateLimiter.Limit> perTenant;
    private final RateLimiterPort fallback;
    private final Runnable onFallback;
    private final AtomicLong fallbacks = new AtomicLong();

    public RedisTokenBucketLimiter(RedisConnector redis, TenantRateLimiter.Limit defaults,
                                   Map<String, TenantRateLimiter.Limit> perTenant, RateLimiterPort fallback,
                                   Runnable onFallback) {
        this.redis = Objects.requireNonNull(redis, "redis");
        this.defaults = Objects.requireNonNull(defaults, "defaults");
        this.perTenant = perTenant == null ? Map.of() : Map.copyOf(perTenant);
        this.fallback = Objects.requireNonNull(fallback, "fallback");
        this.onFallback = onFallback == null ? () -> { } : onFallback;
    }

    @Override
    public TenantRateLimiter.Decision tryAcquire(String tenantId) {
        TenantRateLimiter.Limit limit = perTenant.getOrDefault(tenantId, defaults);
        try {
            @SuppressWarnings("unchecked")
            List<Object> reply = (List<Object>) redis.strings().eval(SCRIPT, ScriptOutputType.MULTI,
                    new String[]{"ratelimit:" + tenantId},
                    Double.toString(limit.permitsPerSecond()), Integer.toString(limit.burst()));
            boolean allowed = ((Number) reply.get(0)).longValue() == 1L;
            return new TenantRateLimiter.Decision(allowed, allowed ? 0 : ((Number) reply.get(1)).longValue());
        } catch (RedisException | ClassCastException | IndexOutOfBoundsException e) {
            fallbacks.incrementAndGet();
            onFallback.run();
            return fallback.tryAcquire(tenantId);
        }
    }

    /** How many decisions were made by the local bucket because Redis did not answer. */
    public long fallbackCount() {
        return fallbacks.get();
    }
}

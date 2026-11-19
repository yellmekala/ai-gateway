// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.redis;

import com.explore.aigateway.core.budget.BudgetLimit;
import com.explore.aigateway.core.budget.BudgetProjection;
import com.explore.aigateway.core.budget.BudgetSnapshot;
import com.explore.aigateway.core.budget.BudgetUsage;
import com.explore.aigateway.core.budget.BudgetWindow;
import com.explore.aigateway.core.budget.Enforcement;
import com.explore.aigateway.core.budget.ProjectionUnavailableException;
import io.lettuce.core.RedisException;
import io.lettuce.core.ScriptOutputType;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

/**
 * The budget projection: one hash per tenant at {@code budget:{tenant}}.
 * <p>
 * Writes go through a Lua script that applies a snapshot only if it is newer than the stored one: a
 * later window; or the same window at a higher usage version; or the same version with a later limit
 * change. The last rule is what lets an operator's new limit take effect when no call has moved the
 * usage since. Lua gives atomicity inside Redis and nothing
 * more; it does not extend to Postgres (ADR-16). What it buys here is that two replicas projecting
 * out of order, or a retried write whose first attempt timed out but landed, can never move the
 * projection backwards.
 */
public final class RedisBudgetProjection implements BudgetProjection {

    static final String WRITE_IF_NEWER = """
            local window  = tonumber(redis.call('HGET', KEYS[1], 'windowStart') or '-1')
            local version = tonumber(redis.call('HGET', KEYS[1], 'version') or '-1')
            local updated = tonumber(redis.call('HGET', KEYS[1], 'updatedAt') or '-1')
            local inWindow  = tonumber(ARGV[1])
            local inVersion = tonumber(ARGV[2])
            local inUpdated = tonumber(ARGV[12])
            if inWindow < window
               or (inWindow == window and (inVersion < version or (inVersion == version and inUpdated <= updated))) then
              return 0
            end
            redis.call('HSET', KEYS[1],
              'windowStart', ARGV[1], 'version', ARGV[2], 'windowSeconds', ARGV[3],
              'settledTokens', ARGV[4], 'settledCost', ARGV[5], 'reservedTokens', ARGV[6], 'reservedCost', ARGV[7],
              'tokenLimit', ARGV[8], 'costCeiling', ARGV[9], 'enforcement', ARGV[10], 'updatedBy', ARGV[11],
              'updatedAt', ARGV[12])
            redis.call('PEXPIRE', KEYS[1], ARGV[13])
            return 1
            """;

    /** Kept past the window end so a late reader still sees a snapshot it can recognise as stale. */
    private static final Duration RETENTION_MARGIN = Duration.ofHours(1);

    private final RedisConnector redis;

    public RedisBudgetProjection(RedisConnector redis) {
        this.redis = redis;
    }

    static String key(String tenantId) {
        return "budget:" + tenantId;
    }

    @Override
    public Optional<BudgetSnapshot> read(String tenantId) {
        Map<String, String> h = call(() -> redis.strings().hgetall(key(tenantId)));
        if (h == null || h.isEmpty()) {
            return Optional.empty();
        }
        Instant start = Instant.ofEpochSecond(Long.parseLong(h.get("windowStart")));
        int seconds = Integer.parseInt(h.get("windowSeconds"));
        BudgetLimit limit = new BudgetLimit(tenantId, emptyToLong(h.get("tokenLimit")), emptyToDecimal(h.get("costCeiling")),
                seconds, Enforcement.valueOf(h.get("enforcement")), h.get("updatedBy"),
                Instant.ofEpochMilli(Long.parseLong(h.get("updatedAt"))));
        BudgetUsage usage = new BudgetUsage(Long.parseLong(h.get("settledTokens")), new BigDecimal(h.get("settledCost")),
                Long.parseLong(h.get("reservedTokens")), new BigDecimal(h.get("reservedCost")),
                Long.parseLong(h.get("version")));
        return Optional.of(new BudgetSnapshot(limit, new BudgetWindow(start, start.plusSeconds(seconds)), usage));
    }

    @Override
    public boolean write(BudgetSnapshot s) {
        long ttlMs = Math.max(1, Duration.between(Instant.now(), s.window().end()).plus(RETENTION_MARGIN).toMillis());
        Long applied = call(() -> redis.strings().eval(WRITE_IF_NEWER, ScriptOutputType.INTEGER,
                new String[]{key(s.limit().tenantId())},
                Long.toString(s.window().start().getEpochSecond()),
                Long.toString(s.usage().version()),
                Integer.toString(s.limit().windowSeconds()),
                Long.toString(s.usage().settledTokens()),
                s.usage().settledCostUsd().toPlainString(),
                Long.toString(s.usage().reservedTokens()),
                s.usage().reservedCostUsd().toPlainString(),
                s.limit().tokenLimit() == null ? "" : s.limit().tokenLimit().toString(),
                s.limit().costCeilingUsd() == null ? "" : s.limit().costCeilingUsd().toPlainString(),
                s.limit().enforcement().name(),
                s.limit().updatedBy(),
                Long.toString(s.limit().updatedAt().toEpochMilli()),
                Long.toString(ttlMs)));
        return applied != null && applied == 1L;
    }

    @Override
    public void invalidate(String tenantId) {
        call(() -> redis.strings().del(key(tenantId)));
    }

    @Override
    public boolean reachable() {
        try {
            return "PONG".equals(redis.strings().ping());
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static <T> T call(java.util.function.Supplier<T> command) {
        try {
            return command.get();
        } catch (RedisException e) {
            throw new ProjectionUnavailableException("budget projection: " + e.getClass().getSimpleName(), e);
        }
    }

    private static Long emptyToLong(String v) {
        return v == null || v.isEmpty() ? null : Long.valueOf(v);
    }

    private static BigDecimal emptyToDecimal(String v) {
        return v == null || v.isEmpty() ? null : new BigDecimal(v);
    }
}

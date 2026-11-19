// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.invocation;

import com.explore.aigateway.adapters.embedding.HashingEmbeddingProvider;
import com.explore.aigateway.api.config.GatewayProperties;
import com.explore.aigateway.api.resilience.ModelGuards;
import com.explore.aigateway.core.budget.BudgetArithmetic;
import com.explore.aigateway.core.budget.BudgetGate;
import com.explore.aigateway.core.budget.BudgetLimit;
import com.explore.aigateway.core.budget.BudgetProjection;
import com.explore.aigateway.core.budget.BudgetSnapshot;
import com.explore.aigateway.core.budget.BudgetStore;
import com.explore.aigateway.core.budget.BudgetUsage;
import com.explore.aigateway.core.budget.BudgetWindow;
import com.explore.aigateway.core.budget.Enforcement;
import com.explore.aigateway.core.budget.ProjectionUnavailableException;
import com.explore.aigateway.core.budget.Reservation;
import com.explore.aigateway.core.budget.ReservationRequest;
import com.explore.aigateway.core.budget.ReservationState;
import com.explore.aigateway.core.cache.CacheTier;
import com.explore.aigateway.core.cache.CacheUnavailableException;
import com.explore.aigateway.core.cache.CachedResponse;
import com.explore.aigateway.core.cache.ResponseCache;
import com.explore.aigateway.core.cache.SemanticCache;
import com.explore.aigateway.core.cache.SemanticCachePolicy;
import com.explore.aigateway.core.concurrency.TenantConcurrencyLimiter;
import com.explore.aigateway.core.invocation.TaskClass;
import com.explore.aigateway.core.ratelimit.TenantRateLimiter;
import com.explore.aigateway.core.security.InjectionClassifier;
import com.explore.aigateway.core.security.Masker;
import com.explore.aigateway.core.security.PatternDetector;
import com.explore.aigateway.core.security.RequestScreen;
import com.explore.aigateway.core.security.RiskPolicy;
import com.explore.aigateway.core.security.SecurityAuditEntry;
import com.explore.aigateway.core.security.SecurityAuditStore;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * In-memory stand-ins for the Phase 4 controls, for orchestration unit tests. Each records the order
 * it was called in, so a test can assert eligibility came before the cache and the reservation after
 * the miss. The same paths run against real Postgres and Redis in the *IT classes.
 */
final class GovernanceDoubles {

    final List<String> calls = new ArrayList<>();
    final MemoryBudgetStore store = new MemoryBudgetStore(calls);
    final MemoryProjection projection = new MemoryProjection(calls);
    final MemoryCache cache = new MemoryCache(calls);
    final MemorySemantic semantic = new MemorySemantic(calls);
    final TenantConcurrencyLimiter limiter;
    final ModelGuards guards = new ModelGuards(new GatewayProperties.Resilience(50, 20, 10, Duration.ofSeconds(30),
            32, Duration.ofMillis(100), 8));
    final MemorySecurityAudit securityAudit = new MemorySecurityAudit();
    final RequestScreen screen = new RequestScreen(new Masker(new PatternDetector()), new InjectionClassifier(),
            new RiskPolicy(new RiskPolicy.Thresholds(new BigDecimal("0.30"), new BigDecimal("0.80")), Map.of()));
    /** A frozen clock: no refill, so a test drains the bucket deterministically and nothing else ever hits it. */
    final java.util.concurrent.atomic.AtomicLong nanos = new java.util.concurrent.atomic.AtomicLong();
    final TenantRateLimiter rateLimiter = new TenantRateLimiter(new TenantRateLimiter.Limit(1, 1000), Map.of(),
            nanos::get);
    final Governance governance;

    GovernanceDoubles(long tokenLimit, Set<TaskClass> semanticOptIn, int tenantCap) {
        BudgetLimit defaults = new BudgetLimit("default", tokenLimit, null, 86_400, Enforcement.HARD_STOP, "test",
                Instant.EPOCH);
        BudgetGate gate = new BudgetGate(store, projection, defaults, Duration.ofMinutes(5));
        limiter = new TenantConcurrencyLimiter(tenantCap);
        SemanticCachePolicy policy = new SemanticCachePolicy(
                semanticOptIn.isEmpty() ? Map.of() : Map.of("tenant-ledger", semanticOptIn), new BigDecimal("0.95"),
                Map.of());
        governance = new Governance(gate, store, cache, semantic, new HashingEmbeddingProvider(), policy,
                Duration.ofMinutes(10), limiter, guards, Duration.ofSeconds(90), screen, rateLimiter, securityAudit,
                new com.explore.aigateway.api.config.GatewayProperties.Streaming(16, Duration.ofMillis(300),
                        Duration.ofSeconds(20), Duration.ofMillis(100), 100_000),
                new com.explore.aigateway.core.sensitivity.SensitivityClassifier(
                        com.explore.aigateway.core.sensitivity.SensitivityPolicy.none()));
    }

    /** Drains the tenant's bucket so the next call is refused. */
    void exhaustRateLimit(String tenantId) {
        for (int i = 0; i < 1000; i++) {
            rateLimiter.tryAcquire(tenantId);
        }
    }

    GovernanceDoubles() {
        this(1_000_000, Set.of(), 8);
    }

    static final class MemorySecurityAudit implements SecurityAuditStore {
        final List<SecurityAuditEntry> entries = new ArrayList<>();

        @Override
        public void append(SecurityAuditEntry entry) {
            entries.add(entry);
        }
    }

    static final class MemoryBudgetStore implements BudgetStore {
        private final List<String> calls;
        final Map<UUID, Reservation> reservations = new HashMap<>();
        final Map<UUID, ReservationState> states = new HashMap<>();
        long settledTokens;
        long reservedTokens;
        long version;

        MemoryBudgetStore(List<String> calls) {
            this.calls = calls;
        }

        BudgetUsage current() {
            return new BudgetUsage(settledTokens, BigDecimal.ZERO, reservedTokens, BigDecimal.ZERO, version);
        }

        @Override
        public Optional<BudgetLimit> findLimit(String tenantId) {
            return Optional.empty();
        }

        @Override
        public void upsertLimit(BudgetLimit limit) {
        }

        @Override
        public BudgetUsage usage(String tenantId, Instant windowStart) {
            return current();
        }

        @Override
        public ReserveOutcome reserve(ReservationRequest request, BudgetLimit limit, BudgetWindow window) {
            calls.add("reserve");
            if (!BudgetArithmetic.admits(limit, current(), request.tokens(), request.costUsd())) {
                return new ReserveOutcome.Denied(BudgetArithmetic.available(limit, current()));
            }
            reservedTokens += request.tokens();
            version++;
            Reservation r = new Reservation(UUID.randomUUID(), request.tenantId(), window.start(),
                    request.idempotencyKey(), request.modelKey(), request.tokens(), request.costUsd(),
                    ReservationState.RESERVED, false, request.at(), request.expiresAt());
            reservations.put(r.id(), r);
            states.put(r.id(), ReservationState.RESERVED);
            return new ReserveOutcome.Reserved(r, current());
        }

        @Override
        public void markProjected(UUID reservationId) {
        }

        @Override
        public BudgetUsage settle(UUID id, long tokens, BigDecimal cost, UUID ledgerId, Instant at) {
            calls.add("settle");
            reservedTokens -= reservations.get(id).estimatedTokens();
            settledTokens += tokens;
            version++;
            states.put(id, ReservationState.SETTLED);
            return current();
        }

        @Override
        public BudgetUsage release(UUID id, ReservationState to, Instant at) {
            calls.add("release");
            reservedTokens -= reservations.get(id).estimatedTokens();
            version++;
            states.put(id, to);
            return current();
        }

        @Override
        public void holdUnknown(UUID id, UUID ledgerId) {
            calls.add("hold");
            states.put(id, ReservationState.UNKNOWN_OUTCOME);
        }

        @Override
        public Optional<Reservation> find(UUID id) {
            return Optional.ofNullable(reservations.get(id));
        }

        @Override
        public List<Reservation> findUnprojected(Instant before) {
            return List.of();
        }

        @Override
        public List<Reservation> findExpired(Instant now) {
            return List.of();
        }

        @Override
        public List<Reservation> findUnknownReservedBefore(Instant before) {
            return List.of();
        }

        @Override
        public List<String> tenantsActiveSince(Instant since) {
            return List.of();
        }

        @Override
        public Held held() {
            long reserved = states.values().stream().filter(s -> s == ReservationState.RESERVED).count();
            long unknown = states.values().stream().filter(s -> s == ReservationState.UNKNOWN_OUTCOME).count();
            return new Held(reserved, unknown, Optional.empty());
        }
    }

    static final class MemoryProjection implements BudgetProjection {
        private final List<String> calls;
        final Map<String, BudgetSnapshot> snapshots = new HashMap<>();
        boolean down;
        boolean failWrites;

        MemoryProjection(List<String> calls) {
            this.calls = calls;
        }

        @Override
        public Optional<BudgetSnapshot> read(String tenantId) {
            calls.add("eligibility");
            check();
            return Optional.ofNullable(snapshots.get(tenantId));
        }

        @Override
        public boolean write(BudgetSnapshot snapshot) {
            check();
            if (failWrites) {
                throw new ProjectionUnavailableException("write failed", null);
            }
            snapshots.put(snapshot.limit().tenantId(), snapshot);
            return true;
        }

        @Override
        public void invalidate(String tenantId) {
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

    static final class MemoryCache implements ResponseCache {
        private final List<String> calls;
        final Map<String, CachedResponse> entries = new HashMap<>();
        boolean down;

        MemoryCache(List<String> calls) {
            this.calls = calls;
        }

        @Override
        public Optional<Hit> get(String tenantId, String key) {
            calls.add("cache");
            if (down) {
                throw new CacheUnavailableException("down", null);
            }
            return Optional.ofNullable(entries.get(key)).map(r -> new Hit(r, CacheTier.L2));
        }

        @Override
        public void put(String tenantId, String key, CachedResponse response) {
            if (down) {
                throw new CacheUnavailableException("down", null);
            }
            entries.put(key, response);
        }

        @Override
        public long purgeTenant(String tenantId) {
            int before = entries.size();
            entries.keySet().removeIf(k -> k.contains(":" + tenantId + ":"));
            return before - entries.size();
        }
    }

    /** Linear scan by cosine similarity; the real filter-inside-the-query behaviour is tested on pgvector. */
    static final class MemorySemantic implements SemanticCache {
        private final List<String> calls;
        final List<Entry> entries = new ArrayList<>();

        MemorySemantic(List<String> calls) {
            this.calls = calls;
        }

        @Override
        public Optional<Hit> lookup(Query q) {
            calls.add("semantic");
            Entry best = null;
            double bestSim = -1;
            for (Entry e : entries) {
                if (!e.tenantId().equals(q.tenantId()) || e.taskClass() != q.taskClass()
                        || !e.modelKey().equals(q.modelKey()) || !e.contextDigest().equals(q.contextDigest())) {
                    continue;
                }
                double sim = 0;
                for (int i = 0; i < q.vector().length; i++) {
                    sim += q.vector()[i] * e.vector()[i];
                }
                if (sim > bestSim) {
                    bestSim = sim;
                    best = e;
                }
            }
            if (best == null || BigDecimal.valueOf(bestSim).compareTo(q.threshold()) < 0) {
                return Optional.empty();
            }
            return Optional.of(new Hit(best.response(), BigDecimal.valueOf(bestSim)));
        }

        @Override
        public void store(Entry entry) {
            entries.add(entry);
        }

        @Override
        public long purgeTenant(String tenantId) {
            return 0;
        }
    }
}

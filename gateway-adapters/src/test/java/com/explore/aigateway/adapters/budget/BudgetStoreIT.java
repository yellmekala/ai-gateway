// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.budget;

import com.explore.aigateway.adapters.persistence.budget.JdbcBudgetStore;
import com.explore.aigateway.adapters.redis.RedisBudgetProjection;
import com.explore.aigateway.adapters.redis.RedisConnector;
import com.explore.aigateway.adapters.support.AbstractIT;
import com.explore.aigateway.core.budget.BudgetLimit;
import com.explore.aigateway.core.budget.BudgetSnapshot;
import com.explore.aigateway.core.budget.BudgetStore;
import com.explore.aigateway.core.budget.BudgetUsage;
import com.explore.aigateway.core.budget.BudgetWindow;
import com.explore.aigateway.core.budget.Enforcement;
import com.explore.aigateway.core.budget.ProjectionUnavailableException;
import com.explore.aigateway.core.budget.Reservation;
import com.explore.aigateway.core.budget.ReservationRequest;
import com.explore.aigateway.core.budget.ReservationState;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plans 4.4 and 4.5 against real Postgres and Redis: the reservation is correct under concurrency,
 * settlement and release move the right columns, and the projection never goes backwards.
 */
@DisplayName("Budget store and projection (plans 4.4, 4.5)")
class BudgetStoreIT extends AbstractIT {

    private static final Instant NOW = Instant.parse("2026-11-09T10:00:00Z");
    private static JdbcBudgetStore store;
    private static RedisConnector redis;

    @BeforeAll
    static void setUp() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl(postgresJdbcUrl() + "&currentSchema=budget_it");
        ds.setUser(postgresUsername());
        ds.setPassword(postgresPassword());
        Flyway.configure().dataSource(ds).schemas("budget_it").load().migrate();
        store = new JdbcBudgetStore(ds, new DataSourceTransactionManager(ds));
        redis = new RedisConnector("redis://" + redisHost() + ":" + redisPort(), Duration.ofMillis(500));
    }

    @AfterAll
    static void tearDown() {
        redis.close();
    }

    private static BudgetLimit limit(String tenant, long tokens) {
        return new BudgetLimit(tenant, tokens, null, 86_400, Enforcement.HARD_STOP, "it", NOW);
    }

    private static ReservationRequest request(String tenant, long tokens) {
        return new ReservationRequest(tenant, "k-" + UUID.randomUUID(), "stub-echo", tokens, new BigDecimal("0.001"),
                NOW, NOW.plus(Duration.ofMinutes(5)));
    }

    @Test
    @DisplayName("16 concurrent reservations of 10 against a limit of 50: exactly 5 admitted, no lost update")
    void reservationIsCorrectUnderConcurrency() throws Exception {
        String tenant = "t-conc-" + UUID.randomUUID();
        BudgetLimit limit = limit(tenant, 50);
        BudgetWindow window = BudgetWindow.containing(NOW, 86_400);
        ExecutorService pool = Executors.newFixedThreadPool(16);
        CountDownLatch gate = new CountDownLatch(1);
        AtomicInteger admitted = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            futures.add(pool.submit(() -> {
                gate.await();
                if (store.reserve(request(tenant, 10), limit, window) instanceof BudgetStore.ReserveOutcome.Reserved) {
                    admitted.incrementAndGet();
                }
                return null;
            }));
        }
        gate.countDown();
        for (Future<?> f : futures) {
            f.get(60, TimeUnit.SECONDS);
        }
        pool.shutdown();

        assertEquals(5, admitted.get());
        BudgetUsage usage = store.usage(tenant, window.start());
        assertEquals(50, usage.reservedTokens());
        assertEquals(5, usage.version(), "one version step per admitted reservation");
    }

    @Test
    @DisplayName("settle moves the estimate out and the actual in; release gives it all back; both are idempotent")
    void settleAndRelease() {
        String tenant = "t-settle-" + UUID.randomUUID();
        BudgetWindow window = BudgetWindow.containing(NOW, 86_400);
        Reservation a = ((BudgetStore.ReserveOutcome.Reserved) store.reserve(request(tenant, 400),
                limit(tenant, 1000), window)).reservation();
        Reservation b = ((BudgetStore.ReserveOutcome.Reserved) store.reserve(request(tenant, 300),
                limit(tenant, 1000), window)).reservation();

        BudgetUsage afterSettle = store.settle(a.id(), 37, new BigDecimal("0.00002"), UUID.randomUUID(), NOW);
        assertEquals(300, afterSettle.reservedTokens());
        assertEquals(37, afterSettle.settledTokens());
        assertEquals(0, new BigDecimal("0.00102").compareTo(afterSettle.reservedCostUsd().add(afterSettle.settledCostUsd())));

        BudgetUsage afterRelease = store.release(b.id(), ReservationState.RELEASED, NOW);
        assertEquals(0, afterRelease.reservedTokens());
        assertEquals(37, afterRelease.settledTokens());

        assertEquals(afterRelease, store.settle(a.id(), 99, BigDecimal.ONE, null, NOW), "second settle is a no-op");
        assertEquals(afterRelease, store.release(b.id(), ReservationState.RELEASED, NOW), "second release is a no-op");
        assertEquals(ReservationState.SETTLED, store.find(a.id()).orElseThrow().state());
    }

    @Test
    @DisplayName("an unknown outcome keeps its capacity held; the reconciler queries find it")
    void unknownHoldsCapacity() {
        String tenant = "t-unknown-" + UUID.randomUUID();
        BudgetWindow window = BudgetWindow.containing(NOW, 86_400);
        Reservation r = ((BudgetStore.ReserveOutcome.Reserved) store.reserve(request(tenant, 200),
                limit(tenant, 1000), window)).reservation();
        store.markProjected(r.id());
        store.holdUnknown(r.id(), UUID.randomUUID());

        assertEquals(200, store.usage(tenant, window.start()).reservedTokens());
        assertTrue(store.findUnknownReservedBefore(NOW.plusSeconds(1)).stream().anyMatch(x -> x.id().equals(r.id())));
        assertFalse(store.findUnprojected(NOW.plusSeconds(60)).stream().anyMatch(x -> x.id().equals(r.id())));
    }

    @Test
    @DisplayName("held() counts open reservations and unknown outcomes, and the oldest unknown (the metrics read it)")
    void heldCounts() {
        BudgetStore.Held before = store.held();
        String tenant = "t-held-" + UUID.randomUUID();
        BudgetWindow window = BudgetWindow.containing(NOW, 86_400);
        Reservation open = ((BudgetStore.ReserveOutcome.Reserved) store.reserve(request(tenant, 100),
                limit(tenant, 1000), window)).reservation();
        Reservation stranded = ((BudgetStore.ReserveOutcome.Reserved) store.reserve(request(tenant, 100),
                limit(tenant, 1000), window)).reservation();
        store.markProjected(stranded.id());
        store.holdUnknown(stranded.id(), UUID.randomUUID());

        BudgetStore.Held during = store.held();
        assertEquals(before.reserved() + 1, during.reserved(), "one open reservation more");
        assertEquals(before.unknownOutcome() + 1, during.unknownOutcome(), "one unknown outcome more");
        assertTrue(during.oldestUnknownReservedAt().isPresent());
        assertFalse(during.oldestUnknownReservedAt().get().isAfter(NOW.plusSeconds(1)),
                "the oldest unknown is no younger than the one just held");

        store.release(open.id(), ReservationState.RELEASED, NOW);
        assertEquals(before.reserved(), store.held().reserved(), "a released reservation is no longer held");
        assertEquals(during.unknownOutcome(), store.held().unknownOutcome(), "the unknown outcome still holds capacity");
    }

    @Test
    @DisplayName("a request larger than what is left is denied, and denial changes nothing")
    void denialChangesNothing() {
        String tenant = "t-deny-" + UUID.randomUUID();
        BudgetWindow window = BudgetWindow.containing(NOW, 86_400);
        var denied = assertInstanceOf(BudgetStore.ReserveOutcome.Denied.class,
                store.reserve(request(tenant, 101), limit(tenant, 100), window));
        assertEquals(100L, denied.available().tokens());
        assertEquals(0, store.usage(tenant, window.start()).reservedTokens());
    }

    @Test
    @DisplayName("the Redis projection is applied only when newer: out-of-order writes cannot move it back")
    void projectionIsVersioned() {
        RedisBudgetProjection projection = new RedisBudgetProjection(redis);
        String tenant = "t-proj-" + UUID.randomUUID();
        BudgetLimit limit = limit(tenant, 1000);
        BudgetWindow window = BudgetWindow.containing(Instant.now(), 86_400);
        BudgetSnapshot v2 = new BudgetSnapshot(limit, window, new BudgetUsage(10, BigDecimal.ZERO, 20, BigDecimal.ZERO, 2));
        BudgetSnapshot v1 = new BudgetSnapshot(limit, window, new BudgetUsage(0, BigDecimal.ZERO, 20, BigDecimal.ZERO, 1));

        assertTrue(projection.write(v2));
        assertFalse(projection.write(v1), "a stale snapshot is refused");
        assertEquals(v2.usage(), projection.read(tenant).orElseThrow().usage());
        assertEquals(1000L, projection.read(tenant).orElseThrow().limit().tokenLimit());

        BudgetWindow next = new BudgetWindow(window.end(), window.end().plusSeconds(86_400));
        assertTrue(projection.write(new BudgetSnapshot(limit, next, BudgetUsage.EMPTY)),
                "a new window replaces the old one even at version 0");
    }

    @Test
    @DisplayName("a later limit change replaces the projection even when usage has not moved since")
    void limitChangeAtTheSameVersionApplies() {
        RedisBudgetProjection projection = new RedisBudgetProjection(redis);
        String tenant = "t-limit-" + UUID.randomUUID();
        BudgetWindow window = BudgetWindow.containing(Instant.now(), 86_400);
        BudgetUsage usage = new BudgetUsage(10, BigDecimal.ZERO, 0, BigDecimal.ZERO, 3);
        BudgetLimit before = new BudgetLimit(tenant, 1000L, null, 86_400, Enforcement.HARD_STOP, "ops",
                Instant.parse("2026-11-09T10:00:00Z"));
        BudgetLimit after = new BudgetLimit(tenant, 5000L, null, 86_400, Enforcement.HARD_STOP, "ops",
                Instant.parse("2026-11-09T11:00:00Z"));

        assertTrue(projection.write(new BudgetSnapshot(before, window, usage)));
        assertTrue(projection.write(new BudgetSnapshot(after, window, usage)),
                "same window, same usage version, later limit change: applied");
        assertEquals(5000L, projection.read(tenant).orElseThrow().limit().tokenLimit());
        assertFalse(projection.write(new BudgetSnapshot(before, window, usage)),
                "the older limit cannot come back");
        assertEquals(5000L, projection.read(tenant).orElseThrow().limit().tokenLimit());
    }

    @Test
    @DisplayName("an unreachable projection fails loudly, and reports not reachable")
    void unreachableProjection() {
        try (RedisConnector dead = new RedisConnector("redis://" + redisHost() + ":1", Duration.ofMillis(300))) {
            RedisBudgetProjection projection = new RedisBudgetProjection(dead);
            assertFalse(projection.reachable());
            assertThrows(ProjectionUnavailableException.class, () -> projection.read("any"));
        }
    }
}

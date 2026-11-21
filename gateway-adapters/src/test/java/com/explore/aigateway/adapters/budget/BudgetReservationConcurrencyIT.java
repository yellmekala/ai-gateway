// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.budget;

import com.explore.aigateway.adapters.support.AbstractIT;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 0 checklist item 9, and a declared <strong>stop condition</strong>:
 * {@code SELECT … FOR UPDATE} must be correct under concurrent load. If it is
 * not, budget correctness needs re-planning before Phase 4 rather than after.
 *
 * <p>ADR-11 states that availability is computed under row lock as
 * {@code limit − settled − active reservations}. That claim rests entirely on
 * the row lock actually serialising concurrent readers. This test verifies the
 * database behaviour the design assumes — it is not a test of application code,
 * because there is no application code yet. That is deliberate: the assumption
 * is load-bearing for four later phases, so it gets checked before anything is
 * built on it.
 *
 * <p><strong>Raw JDBC on purpose.</strong> No Spring, no JPA, no transaction
 * annotations. Those would put a framework's interpretation of transaction
 * boundaries between the test and the behaviour under examination, which is
 * precisely what must not be in the way here.
 *
 * <p><strong>Why there is a negative control.</strong> A concurrency test that
 * passes proves nothing on its own — it may simply never have raced. The second
 * test runs the identical workload with the lock removed and asserts that
 * over-commitment <em>does</em> occur. Together the pair shows that the test can
 * detect the failure and that the lock is what prevents it.
 */
@DisplayName("Budget reservation under concurrency (ADR-11 stop condition)")
class BudgetReservationConcurrencyIT extends AbstractIT {

    /** Eight workers matches the logical processor count on the target machine. */
    private static final int CONCURRENT_WORKERS = 8;

    /** Each worker attempts to reserve this many tokens. */
    private static final int TOKENS_PER_REQUEST = 10;

    /** Limit is deliberately not a multiple of workers × request. */
    private static final int WINDOW_LIMIT_TOKENS = 50;

    /** Only five requests of ten tokens fit inside a fifty token window. */
    private static final int EXPECTED_GRANTS = WINDOW_LIMIT_TOKENS / TOKENS_PER_REQUEST;

    private static final String TENANT_ID = "tenant-phase0-spike";

    @BeforeEach
    void resetSpikeTable() throws Exception {
        try (Connection connection = newConnection();
             Statement statement = connection.createStatement()) {

            // A throwaway shape for the spike. The real table is owned by
            // Flyway and SCHEMA_DESIGN.md from Phase 1; nothing here should be
            // mistaken for the production schema.
            statement.execute("DROP TABLE IF EXISTS spike_budget_window_usage");
            statement.execute("""
                    CREATE TABLE spike_budget_window_usage (
                        tenant_id               TEXT    PRIMARY KEY,
                        limit_tokens            BIGINT  NOT NULL,
                        settled_tokens          BIGINT  NOT NULL DEFAULT 0,
                        active_reserved_tokens  BIGINT  NOT NULL DEFAULT 0
                    )
                    """);

            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO spike_budget_window_usage (tenant_id, limit_tokens) VALUES (?, ?)")) {
                insert.setString(1, TENANT_ID);
                insert.setLong(2, WINDOW_LIMIT_TOKENS);
                insert.executeUpdate();
            }
        }
    }

    @Test
    @DisplayName("FOR UPDATE serialises readers: the window is never over-committed")
    void rowLockPreventsOverCommitment() throws Exception {
        ConcurrencyResult result = runConcurrentReservations(true);

        assertEquals(EXPECTED_GRANTS, result.granted(),
                "Exactly " + EXPECTED_GRANTS + " reservations of " + TOKENS_PER_REQUEST
                        + " tokens fit in a " + WINDOW_LIMIT_TOKENS + " token window. "
                        + "More grants than this means the row lock did not serialise readers.");

        assertEquals(WINDOW_LIMIT_TOKENS, result.finalReservedTokens(),
                "active_reserved_tokens should land exactly on the limit");

        assertTrue(result.finalReservedTokens() <= WINDOW_LIMIT_TOKENS,
                "ADR-11 requires available = limit - settled - active_reserved to never go "
                        + "negative. Reserved " + result.finalReservedTokens()
                        + " against a limit of " + WINDOW_LIMIT_TOKENS + ".");
    }

    @Test
    @DisplayName("negative control: without the lock the same workload over-commits")
    void withoutRowLockTheWindowIsOverCommitted() throws Exception {
        ConcurrencyResult result = runConcurrentReservations(false);

        assertTrue(result.granted() > EXPECTED_GRANTS,
                "Expected the unlocked read-then-write to produce a lost update and grant "
                        + "more than " + EXPECTED_GRANTS + " reservations, but it granted "
                        + result.granted() + ". If this assertion fails, the race window was "
                        + "not wide enough and the positive test above proves less than it "
                        + "appears to.");

        assertTrue(result.finalReservedTokens() < (long) result.granted() * TOKENS_PER_REQUEST,
                "Lost updates should leave the stored counter BELOW the tokens actually "
                        + "granted: " + result.granted() + " grants of " + TOKENS_PER_REQUEST
                        + " tokens were issued, but the row records only "
                        + result.finalReservedTokens() + ". The counter does not merely drift "
                        + "- it under-reports consumption while over-granting, which is the "
                        + "failure ADR-11 exists to prevent.");
    }

    /**
     * Runs {@link #CONCURRENT_WORKERS} reservation attempts simultaneously.
     *
     * <p>Every worker performs the read-compute-write sequence the real budget
     * path will perform: read current usage, compute availability in Java,
     * write the new total. The computed write matters — an in-database
     * {@code SET x = x + ?} would be row-atomic on its own and would hide the
     * very race this is examining.
     *
     * @param useRowLock whether the read takes {@code FOR UPDATE}
     */
    private ConcurrencyResult runConcurrentReservations(boolean useRowLock) throws Exception {
        String selectSql = "SELECT limit_tokens, settled_tokens, active_reserved_tokens "
                + "FROM spike_budget_window_usage WHERE tenant_id = ?"
                + (useRowLock ? " FOR UPDATE" : "");

        CountDownLatch startGate = new CountDownLatch(1);
        AtomicInteger granted = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(CONCURRENT_WORKERS);

        try {
            List<Callable<Void>> workers = new ArrayList<>();
            for (int i = 0; i < CONCURRENT_WORKERS; i++) {
                workers.add(() -> {
                    startGate.await();
                    attemptReservation(selectSql, useRowLock, granted);
                    return null;
                });
            }

            List<Future<Void>> futures = new ArrayList<>();
            for (Callable<Void> worker : workers) {
                futures.add(pool.submit(worker));
            }

            // Release every worker at once to maximise contention.
            startGate.countDown();

            for (Future<Void> future : futures) {
                future.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        return new ConcurrencyResult(granted.get(), readReservedTokens());
    }

    private void attemptReservation(String selectSql, boolean useRowLock, AtomicInteger granted)
            throws Exception {

        try (Connection connection = newConnection()) {
            connection.setAutoCommit(false);

            long limit;
            long settled;
            long reserved;

            try (PreparedStatement select = connection.prepareStatement(selectSql)) {
                select.setString(1, TENANT_ID);
                try (ResultSet rs = select.executeQuery()) {
                    if (!rs.next()) {
                        connection.rollback();
                        return;
                    }
                    limit = rs.getLong("limit_tokens");
                    settled = rs.getLong("settled_tokens");
                    reserved = rs.getLong("active_reserved_tokens");
                }
            }

            if (!useRowLock) {
                // Widen the read-to-write window so the lost update is
                // demonstrable rather than occasional. Without the lock this
                // race exists regardless; the delay only makes it reliable
                // enough to assert on.
                Thread.sleep(75);
            }

            long available = limit - settled - reserved;
            if (available < TOKENS_PER_REQUEST) {
                connection.rollback();
                return;
            }

            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE spike_budget_window_usage SET active_reserved_tokens = ? "
                            + "WHERE tenant_id = ?")) {
                update.setLong(1, reserved + TOKENS_PER_REQUEST);
                update.setString(2, TENANT_ID);
                update.executeUpdate();
            }

            connection.commit();
            granted.incrementAndGet();
        }
    }

    private long readReservedTokens() throws Exception {
        try (Connection connection = newConnection();
             PreparedStatement select = connection.prepareStatement(
                     "SELECT active_reserved_tokens FROM spike_budget_window_usage "
                             + "WHERE tenant_id = ?")) {
            select.setString(1, TENANT_ID);
            try (ResultSet rs = select.executeQuery()) {
                assertTrue(rs.next(), "the spike row should exist");
                return rs.getLong(1);
            }
        }
    }

    private static Connection newConnection() throws Exception {
        return DriverManager.getConnection(
                postgresJdbcUrl(), postgresUsername(), postgresPassword());
    }

    private record ConcurrencyResult(int granted, long finalReservedTokens) {
    }
}

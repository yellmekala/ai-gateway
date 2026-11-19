// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.redis;

import com.explore.aigateway.adapters.support.AbstractIT;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisCommandTimeoutException;
import io.lettuce.core.RedisConnectionException;
import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.sync.RedisCommands;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 0 checklist item 6: Lua executes on Redis 7, atomicity holds
 * <em>within</em> Redis, and the behaviour under mid-script connection loss is
 * established rather than assumed.
 *
 * <p>That last point is the one ADR-16 turns on. The admission projection is a
 * Lua script because Lua gives atomicity inside Redis — and that is
 * <strong>all</strong> it gives. It does not extend to Postgres. Any wording
 * implying a cross-store transaction is the error ADR-16 exists to correct, and
 * the third test here shows concretely why: the client can fail to learn an
 * outcome that the server has already applied.
 *
 * <p>Deliberately no Spring Data Redis. This verifies Redis behaviour, not a
 * template abstraction over it.
 */
@DisplayName("Redis Lua and failure behaviour (ADR-16 / ADR-3)")
class RedisLuaProjectionIT extends AbstractIT {

    /**
     * The admission projection in miniature: read current usage, refuse if the
     * request would exceed the limit, otherwise add and return the new total.
     *
     * <p>Returns -1 for refusal rather than raising, because a refusal is an
     * expected outcome of a control, not an error.
     *
     * <p>Note the read and the write are in one script. That is the entire
     * point: in the Postgres spike the same read-compute-write sequence lost
     * updates without a row lock. Here Redis's single-threaded execution model
     * provides the serialisation instead.
     */
    private static final String RESERVE_SCRIPT = """
            local current = tonumber(redis.call('GET', KEYS[1]) or '0')
            local request = tonumber(ARGV[1])
            local limit   = tonumber(ARGV[2])
            if current + request > limit then
              return -1
            end
            local updated = current + request
            redis.call('SET', KEYS[1], updated)
            return updated
            """;

    /**
     * Sets a marker, then burns CPU inside the script. Used to hold the server
     * busy long enough for a client-side timeout to fire while the script is
     * still running.
     */
    private static final String SLOW_MARKER_SCRIPT = """
            redis.call('SET', KEYS[1], ARGV[1])
            local sink = 0
            for i = 1, tonumber(ARGV[2]) do
              sink = sink + i
            end
            return sink
            """;

    private static final int CONCURRENT_WORKERS = 8;
    private static final int TOKENS_PER_REQUEST = 10;
    private static final int WINDOW_LIMIT_TOKENS = 50;
    private static final int EXPECTED_GRANTS = WINDOW_LIMIT_TOKENS / TOKENS_PER_REQUEST;

    private static final String BUDGET_KEY = "budget:tenant-phase0-spike:window-1";
    private static final String MARKER_KEY = "spike:marker";

    private RedisClient client;
    private StatefulRedisConnection<String, String> connection;

    @BeforeEach
    void connectAndClear() {
        client = RedisClient.create(redisUri());
        connection = client.connect();
        connection.sync().flushall();
    }

    @AfterEach
    void disconnect() {
        if (connection != null) {
            connection.close();
        }
        if (client != null) {
            client.shutdown();
        }
    }

    @Test
    @DisplayName("Lua executes on Redis 7 and enforces the limit")
    void luaScriptExecutesAndEnforcesLimit() {
        RedisCommands<String, String> commands = connection.sync();

        Long first = commands.eval(RESERVE_SCRIPT, ScriptOutputType.INTEGER,
                new String[]{BUDGET_KEY}, "30", String.valueOf(WINDOW_LIMIT_TOKENS));
        assertEquals(30L, first, "first reservation of 30 should be admitted");

        Long second = commands.eval(RESERVE_SCRIPT, ScriptOutputType.INTEGER,
                new String[]{BUDGET_KEY}, "20", String.valueOf(WINDOW_LIMIT_TOKENS));
        assertEquals(50L, second, "second reservation of 20 should reach the limit exactly");

        Long refused = commands.eval(RESERVE_SCRIPT, ScriptOutputType.INTEGER,
                new String[]{BUDGET_KEY}, "10", String.valueOf(WINDOW_LIMIT_TOKENS));
        assertEquals(-1L, refused, "a request beyond the limit should be refused, not clamped");

        assertEquals("50", connection.sync().get(BUDGET_KEY),
                "a refused request must not alter the stored projection");
    }

    @Test
    @DisplayName("script execution is atomic within Redis under concurrency")
    void scriptExecutionIsAtomicWithinRedis() throws Exception {
        CountDownLatch startGate = new CountDownLatch(1);
        AtomicInteger granted = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(CONCURRENT_WORKERS);

        try {
            List<Callable<Void>> workers = new ArrayList<>();
            for (int i = 0; i < CONCURRENT_WORKERS; i++) {
                workers.add(() -> {
                    // A connection per worker: sharing one would serialise on
                    // the client side and prove nothing about the server.
                    try (StatefulRedisConnection<String, String> workerConnection = client.connect()) {
                        startGate.await();
                        Long result = workerConnection.sync().eval(
                                RESERVE_SCRIPT, ScriptOutputType.INTEGER,
                                new String[]{BUDGET_KEY},
                                String.valueOf(TOKENS_PER_REQUEST),
                                String.valueOf(WINDOW_LIMIT_TOKENS));
                        if (result != null && result >= 0) {
                            granted.incrementAndGet();
                        }
                    }
                    return null;
                });
            }

            List<Future<Void>> futures = new ArrayList<>();
            for (Callable<Void> worker : workers) {
                futures.add(pool.submit(worker));
            }
            startGate.countDown();

            for (Future<Void> future : futures) {
                future.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertEquals(EXPECTED_GRANTS, granted.get(),
                "Redis executes scripts one at a time, so exactly " + EXPECTED_GRANTS
                        + " of " + CONCURRENT_WORKERS + " concurrent requests should be "
                        + "admitted. More would mean the read-compute-write inside the "
                        + "script interleaved, which Redis's execution model forbids.");

        assertEquals(String.valueOf(WINDOW_LIMIT_TOKENS), connection.sync().get(BUDGET_KEY),
                "the projection should land exactly on the limit, with no lost updates");
    }

    @Test
    @DisplayName("a client timeout does not undo a script the server already applied")
    void clientTimeoutDoesNotRollBackServerSideEffect() {
        try (StatefulRedisConnection<String, String> slowConnection = client.connect()) {
            slowConnection.setTimeout(Duration.ofMillis(50));

            // The script sets the marker immediately, then burns time. The
            // client gives up before the reply arrives.
            assertThrows(RedisCommandTimeoutException.class, () ->
                            slowConnection.sync().eval(
                                    SLOW_MARKER_SCRIPT, ScriptOutputType.INTEGER,
                                    new String[]{MARKER_KEY}, "applied", "40000000"),
                    "the slow script should exceed the 50ms client timeout");
        }

        // Fresh connection: did the write survive the client giving up?
        try (StatefulRedisConnection<String, String> verifyConnection = client.connect()) {
            String marker = verifyConnection.sync().get(MARKER_KEY);

            assertNotNull(marker,
                    "The server applied the write before the client timed out. If this is "
                            + "null the timing needs adjusting, not the conclusion.");
            assertEquals("applied", marker,
                    "ADR-16 in one assertion: the client did not learn the outcome, but the "
                            + "server applied it anyway. A projection write that times out is "
                            + "UNKNOWN, not FAILED — which is why the reconciler exists and why "
                            + "'atomic' is the wrong word for anything spanning two stores.");
        }
    }

    @Test
    @DisplayName("an unreachable Redis fails loudly rather than silently permitting")
    void unreachableRedisFailsClosed() {
        // Port 1 is reserved and nothing listens on it.
        RedisClient deadClient = RedisClient.create("redis://" + redisHost() + ":1");
        try {
            assertThrows(RedisConnectionException.class, deadClient::connect,
                    "ADR-3: budget fails closed. An unreachable projection must raise, so the "
                            + "caller can return GOVERNANCE_UNAVAILABLE and the instance can "
                            + "leave rotation. A control that degrades to permissive is not a "
                            + "control.");
        } finally {
            deadClient.shutdown();
        }
    }

    @Test
    @DisplayName("Redis reports version 7")
    void redisIsVersionSeven() {
        String info = connection.sync().info("server");
        assertTrue(info.contains("redis_version:7"),
                "Expected Redis 7 for Lua and the commands this design relies on. Got: "
                        + info.lines().filter(line -> line.startsWith("redis_version"))
                        .findFirst().orElse("unknown"));
    }

    private static String redisUri() {
        return "redis://" + redisHost() + ":" + redisPort();
    }
}

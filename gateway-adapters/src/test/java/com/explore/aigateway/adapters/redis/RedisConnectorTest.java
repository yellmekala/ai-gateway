// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.redis;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 4 hardening. A Redis that is silent rather than refusing (a dropped route, a blackholed
 * address) accepts the TCP connection and never answers. A refused port fails instantly and hides the
 * problem; a silent one is what turns every request thread into a queue behind a connect attempt.
 * The connector must cost the outage one attempt per back-off interval, not one per thread.
 */
@DisplayName("Redis connector under a silent Redis")
class RedisConnectorTest {

    @Test
    @DisplayName("20 concurrent callers against a Redis that never answers cost a few connect attempts, not 20")
    void silentRedisCostsOneAttemptNotOnePerThread() throws Exception {
        List<Socket> held = new CopyOnWriteArrayList<>();
        AtomicInteger accepted = new AtomicInteger();
        try (ServerSocket silent = new ServerSocket(0, 100, InetAddress.getLoopbackAddress());
             RedisConnector connector = new RedisConnector("redis://127.0.0.1:" + silent.getLocalPort(),
                     Duration.ofMillis(300))) {
            Thread acceptor = new Thread(() -> {
                try {
                    while (!silent.isClosed()) {
                        held.add(silent.accept());
                        accepted.incrementAndGet();
                    }
                } catch (IOException closed) {
                    // The test is over.
                }
            });
            acceptor.setDaemon(true);
            acceptor.start();

            ExecutorService pool = Executors.newFixedThreadPool(20);
            long start = System.nanoTime();
            List<Future<Boolean>> failed = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                failed.add(pool.submit(() -> {
                    try {
                        connector.strings().ping();
                        return false;
                    } catch (RuntimeException expected) {
                        return true;
                    }
                }));
            }
            for (Future<Boolean> f : failed) {
                assertTrue(f.get(30, TimeUnit.SECONDS), "every caller sees a failure, none hangs and none succeeds");
            }
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            pool.shutdownNow();

            assertTrue(accepted.get() <= 3, "connect attempts that reached the server: " + accepted.get()
                    + " (twenty would mean every thread tried for itself)");
            assertTrue(elapsedMs < 8_000, "the whole burst took " + elapsedMs + " ms");
        } finally {
            for (Socket s : held) {
                s.close();
            }
        }
    }

    @Test
    @DisplayName("after the back-off a later caller probes again: an outage ends without a restart")
    void probesAgainAfterTheBackoff() throws Exception {
        try (ServerSocket silent = new ServerSocket(0, 10, InetAddress.getLoopbackAddress());
             RedisConnector connector = new RedisConnector("redis://127.0.0.1:" + silent.getLocalPort(),
                     Duration.ofMillis(200))) {
            AtomicInteger accepted = new AtomicInteger();
            List<Socket> held = new CopyOnWriteArrayList<>();
            Thread acceptor = new Thread(() -> {
                try {
                    while (!silent.isClosed()) {
                        held.add(silent.accept());
                        accepted.incrementAndGet();
                    }
                } catch (IOException closed) {
                    // The test is over.
                }
            });
            acceptor.setDaemon(true);
            acceptor.start();

            try {
                connector.strings().ping();
            } catch (RuntimeException expected) {
                // first attempt: the server never answers
            }
            int afterFirst = accepted.get();
            Thread.sleep(RedisConnector.RETRY_AFTER.toMillis() + 300);
            try {
                connector.strings().ping();
            } catch (RuntimeException expected) {
                // second attempt, after the back-off
            }
            assertTrue(accepted.get() > afterFirst, "a second connect attempt was made after the back-off");
            assertEquals(true, afterFirst >= 1);
            for (Socket s : held) {
                s.close();
            }
        }
    }
}

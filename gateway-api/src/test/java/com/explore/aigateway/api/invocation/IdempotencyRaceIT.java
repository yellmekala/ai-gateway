// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.invocation;

import com.explore.aigateway.api.support.AbstractApiIT;
import com.explore.aigateway.api.support.TestTokens;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * RELEASE-BLOCKING. Concurrent requests with one key must execute the provider once.
 */
@DisplayName("Idempotency under concurrency (plan 1.6, release-blocking)")
class IdempotencyRaceIT extends AbstractApiIT {

    @Autowired
    JdbcTemplate jdbc;

    @Test
    @DisplayName("12 concurrent requests with one key: exactly one execution")
    void concurrentSameKeyExecutesOnce() throws Exception {
        String tenant = "tenant-race-" + UUID.randomUUID();
        String token = TestTokens.consumer(tenant);
        String key = "race-" + UUID.randomUUID();
        int threads = 12;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Future<Reply>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                return chat(token, key, chatBody("same body every time"));
            }));
        }
        start.countDown();
        List<Reply> replies = new ArrayList<>();
        for (Future<Reply> f : futures) {
            replies.add(f.get());
        }
        pool.shutdown();

        long executed = replies.stream().filter(r -> r.status() == 200 && "OK".equals(r.text("status"))).count();
        long replayed = replies.stream().filter(r -> r.status() == 200 && "IDEMPOTENT_REPLAY".equals(r.text("status"))).count();
        long inProgress = replies.stream().filter(r -> r.status() == 409).count();

        assertEquals(1, executed, "exactly one request may execute");
        assertEquals(threads, executed + replayed + inProgress, "every other request is a replay or a 409");

        Integer okRows = jdbc.queryForObject(
                "SELECT count(*) FROM invocation_ledger WHERE tenant_id = ? AND idempotency_key = ? AND status = 'OK'",
                Integer.class, tenant, key);
        assertEquals(1, okRows, "one execution means one OK ledger row");
    }

    @Test
    @DisplayName("a completed key replays without executing; a different body under it is 422")
    void replayAndMismatch() {
        String token = TestTokens.consumer("tenant-replay");
        String key = "replay-" + UUID.randomUUID();

        Reply first = chat(token, key, chatBody("original body"));
        Reply again = chat(token, key, chatBody("original body"));
        Reply reused = chat(token, key, chatBody("a different body"));

        assertEquals("OK", first.text("status"));
        assertEquals(200, again.status());
        assertEquals("IDEMPOTENT_REPLAY", again.text("status"));
        assertEquals(first.text("invocationId"), again.text("replayOf"));
        assertNull(again.text("output"), "the gateway keeps no response text to replay");
        assertEquals(422, reused.status());
        assertEquals("IDEMPOTENCY_KEY_REUSED", reused.text("code"));
    }

    @Test
    @DisplayName("NOT_SENT releases the key; UNKNOWN_OUTCOME holds it")
    void keyActionsAfterFailure() {
        String token = TestTokens.consumer("tenant-keys");

        String notSentKey = "ns-" + UUID.randomUUID();
        assertEquals(503, chat(token, notSentKey, chatBody("[[stub:fail=NOT_SENT]] x")).status());
        Integer remaining = jdbc.queryForObject(
                "SELECT count(*) FROM idempotency_record WHERE tenant_id = 'tenant-keys' AND idempotency_key = ?",
                Integer.class, notSentKey);
        assertEquals(0, remaining, "a call that never left must free its key for an honest retry");

        String unknownKey = "uk-" + UUID.randomUUID();
        assertEquals(504, chat(token, unknownKey, chatBody("[[stub:fail=UNKNOWN]] x")).status());
        Reply retry = chat(token, unknownKey, chatBody("[[stub:fail=UNKNOWN]] x"));
        assertEquals(409, retry.status());
        assertEquals("IDEMPOTENCY_UNKNOWN_OUTCOME", retry.text("code"));
        assertTrue(retry.text("invocationId") != null, "the caller is pointed at the evidence");
    }
}

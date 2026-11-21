// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.cache;

import com.explore.aigateway.adapters.redis.RedisConnector;
import com.explore.aigateway.adapters.support.AbstractIT;
import com.explore.aigateway.core.cache.CacheKeys;
import com.explore.aigateway.core.cache.CacheTier;
import com.explore.aigateway.core.cache.CachedResponse;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 4.2: the in-process tier. It answers without Redis, expires on its own short TTL, and is
 * bounded, so a hot tenant cannot grow the heap.
 */
@DisplayName("L1 in-process cache (plan 4.2)")
class L1CacheIT extends AbstractIT {

    private static RedisConnector redis;
    private static final AesGcmCipher CIPHER = AesGcmCipher.ephemeral();

    @BeforeAll
    static void connect() {
        redis = new RedisConnector("redis://" + redisHost() + ":" + redisPort(), Duration.ofMillis(500));
    }

    @AfterAll
    static void close() {
        redis.close();
    }

    private static String key(String tenant) {
        return CacheKeys.tenantPrefix(tenant) + UUID.randomUUID();
    }

    private static CachedResponse response(String text) {
        return new CachedResponse(text, "stub-echo", Instant.now());
    }

    @Test
    @DisplayName("a warm entry is answered from L1 even when Redis has lost everything")
    void l1AnswersWithoutRedis() {
        TieredResponseCache cache = new TieredResponseCache(redis, CIPHER, Duration.ofSeconds(30), 100,
                Duration.ofMinutes(10));
        String key = key("tenant-l1");
        cache.put("tenant-l1", key, response("warm"));
        redis.strings().del(key);

        var hit = cache.get("tenant-l1", key).orElseThrow();
        assertEquals(CacheTier.L1, hit.tier());
        assertEquals("warm", hit.response().output());
    }

    @Test
    @DisplayName("L1 expires on its own TTL; L2 then answers and refills L1")
    void l1ExpiresThenL2Answers() throws InterruptedException {
        TieredResponseCache cache = new TieredResponseCache(redis, CIPHER, Duration.ofMillis(150), 100,
                Duration.ofMinutes(10));
        String key = key("tenant-l1-ttl");
        cache.put("tenant-l1-ttl", key, response("ttl"));
        assertEquals(CacheTier.L1, cache.get("tenant-l1-ttl", key).orElseThrow().tier());

        Thread.sleep(400);

        assertEquals(CacheTier.L2, cache.get("tenant-l1-ttl", key).orElseThrow().tier(), "L1 aged out");
        assertEquals(CacheTier.L1, cache.get("tenant-l1-ttl", key).orElseThrow().tier(), "and was refilled from L2");
    }

    @Test
    @DisplayName("L1 is bounded: 200 entries into a 10-entry L1 leaves at most 10 answerable without Redis")
    void l1IsBounded() {
        TieredResponseCache cache = new TieredResponseCache(redis, CIPHER, Duration.ofMinutes(5), 10,
                Duration.ofMinutes(10));
        java.util.List<String> keys = new java.util.ArrayList<>();
        for (int i = 0; i < 200; i++) {
            String key = key("tenant-l1-bound");
            keys.add(key);
            cache.put("tenant-l1-bound", key, response("entry " + i));
        }
        redis.strings().del(keys.toArray(String[]::new));

        long answerable = keys.stream().filter(k -> cache.get("tenant-l1-bound", k).isPresent()).count();
        assertTrue(answerable >= 1 && answerable <= 10, "answerable from L1: " + answerable);
    }
}

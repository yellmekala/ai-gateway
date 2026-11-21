// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.cache;

import com.explore.aigateway.adapters.redis.RedisConnector;
import com.explore.aigateway.adapters.redis.RedisPersistenceInspector;
import com.explore.aigateway.adapters.support.AbstractIT;
import com.explore.aigateway.core.cache.CacheTier;
import com.explore.aigateway.core.cache.CacheUnavailableException;
import com.explore.aigateway.core.cache.CachedResponse;
import com.explore.aigateway.core.cache.CacheKeys;
import com.explore.aigateway.core.cache.ResponseCache;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 4.3: the controls that make storing content in a cache acceptable. TTL on every entry,
 * encryption at rest bound to the key, per-tenant purge, and the semantic table kept out of WAL
 * (so out of replicas and physical backups).
 */
@DisplayName("Cache tier controls (plan 4.3)")
class CacheControlsIT extends AbstractIT {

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

    private static TieredResponseCache cache() {
        return new TieredResponseCache(redis, CIPHER, Duration.ofSeconds(60), 100, Duration.ofMinutes(10));
    }

    private static String key(String tenant) {
        return CacheKeys.tenantPrefix(tenant) + UUID.randomUUID();
    }

    @Test
    @DisplayName("every L2 entry has a TTL no longer than configured")
    void entriesExpire() {
        String key = key("tenant-ttl");
        cache().put("tenant-ttl", key, new CachedResponse("answer", "stub-echo", Instant.now()));
        long pttl = redis.strings().pttl(key);
        assertTrue(pttl > 0 && pttl <= Duration.ofMinutes(10).toMillis(), "PTTL was " + pttl);
    }

    @Test
    @DisplayName("what Redis holds is ciphertext: the plaintext never appears in the stored bytes")
    void storedEncrypted() {
        String secret = "settlement figure 4417.22 for account ACC-7";
        String key = key("tenant-enc");
        cache().put("tenant-enc", key, new CachedResponse(secret, "stub-echo", Instant.now()));
        byte[] stored = redis.binary().get(key);
        assertFalse(new String(stored, StandardCharsets.ISO_8859_1).contains("4417.22"));
        assertEquals(secret, cache().get("tenant-enc", key).orElseThrow().response().output(),
                "a fresh cache instance (empty L1) decrypts from L2");
    }

    @Test
    @DisplayName("a ciphertext copied under another tenant's key fails authentication and is never served")
    void movedCiphertextIsRejected() {
        String original = key("tenant-a");
        cache().put("tenant-a", original, new CachedResponse("for tenant a only", "stub-echo", Instant.now()));
        String foreign = key("tenant-b");
        redis.binary().set(foreign, redis.binary().get(original));

        assertThrows(CacheUnavailableException.class, () -> cache().get("tenant-b", foreign));
    }

    @Test
    @DisplayName("a key outside the caller's namespace is refused outright")
    void namespaceEnforced() {
        assertThrows(IllegalArgumentException.class, () -> cache().get("tenant-a", key("tenant-b")));
    }

    @Test
    @DisplayName("purge removes one tenant's entries from L1 and L2 and leaves every other tenant's")
    void purgeIsPerTenant() {
        TieredResponseCache cache = cache();
        String a1 = key("tenant-purge-a");
        String a2 = key("tenant-purge-a");
        String b1 = key("tenant-purge-ab");
        cache.put("tenant-purge-a", a1, new CachedResponse("x", "m", Instant.now()));
        cache.put("tenant-purge-a", a2, new CachedResponse("y", "m", Instant.now()));
        cache.put("tenant-purge-ab", b1, new CachedResponse("z", "m", Instant.now()));

        assertEquals(2, cache.purgeTenant("tenant-purge-a"));
        assertTrue(cache.get("tenant-purge-a", a1).isEmpty(), "gone from L1 and L2");
        assertTrue(cache.get("tenant-purge-ab", b1).isPresent(), "a tenant whose id shares a prefix is untouched");
    }

    @Test
    @DisplayName("a tenant id with separator or glob characters is hashed, so it cannot widen a purge")
    void unsafeTenantIdsAreHashed() {
        String prefix = CacheKeys.tenantPrefix("a:*");
        assertFalse(prefix.contains("*"));
        assertEquals(2, prefix.chars().filter(c -> c == ':').count());
    }

    @Test
    @DisplayName("L1 answers without Redis once warm, and says which tier answered")
    void tiersAreReported() {
        TieredResponseCache cache = cache();
        String key = key("tenant-tier");
        cache.put("tenant-tier", key, new CachedResponse("hot", "m", Instant.now()));
        assertEquals(CacheTier.L1, cache.get("tenant-tier", key).orElseThrow().tier());
        assertEquals(CacheTier.L2, cache().get("tenant-tier", key).orElseThrow().tier());
    }

    @Test
    @DisplayName("the semantic cache table is UNLOGGED: kept out of WAL, replicas and physical backups")
    void semanticTableIsUnlogged() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl(postgresJdbcUrl() + "&currentSchema=cache_controls_it");
        ds.setUser(postgresUsername());
        ds.setPassword(postgresPassword());
        Flyway.configure().dataSource(ds).schemas("cache_controls_it").load().migrate();
        String persistence = JdbcClient.create(ds).sql("""
                        SELECT c.relpersistence FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
                         WHERE n.nspname = 'cache_controls_it' AND c.relname = 'semantic_cache_entry'
                        """)
                .query(String.class).single();
        assertEquals("u", persistence);
    }

    @Test
    @DisplayName("the persistence inspector sees Redis snapshots, and sees them switched off")
    void persistenceIsVisible() {
        // The stock image snapshots to disk. This is the situation the startup warning exists for.
        assertTrue(RedisPersistenceInspector.inspect(redis).orElseThrow().persistent());

        redis.strings().configSet("save", "");
        redis.strings().configSet("appendonly", "no");
        assertFalse(RedisPersistenceInspector.inspect(redis).orElseThrow().persistent(),
                "a cache instance run with save \"\" and appendonly no writes nothing to disk");
    }

    @Test
    @DisplayName("an unreachable Redis gives no answer rather than a guess")
    void persistenceUnknownWhenUnreachable() {
        try (RedisConnector dead = new RedisConnector("redis://" + redisHost() + ":1", Duration.ofMillis(300))) {
            assertTrue(RedisPersistenceInspector.inspect(dead).isEmpty());
        }
    }

    @Test
    @DisplayName("Redis down: every operation fails as CacheUnavailable, which callers treat as a miss")
    void redisDownIsCacheUnavailable() {
        try (RedisConnector dead = new RedisConnector("redis://" + redisHost() + ":1", Duration.ofMillis(300))) {
            ResponseCache cache = new TieredResponseCache(dead, CIPHER, Duration.ofSeconds(60), 100,
                    Duration.ofMinutes(10));
            assertThrows(CacheUnavailableException.class, () -> cache.get("t", key("t")));
            assertThrows(CacheUnavailableException.class,
                    () -> cache.put("t", key("t"), new CachedResponse("x", "m", Instant.now())));
        }
    }
}

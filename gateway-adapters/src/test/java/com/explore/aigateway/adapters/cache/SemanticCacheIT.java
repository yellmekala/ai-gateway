// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.cache;

import com.explore.aigateway.adapters.embedding.HashingEmbeddingProvider;
import com.explore.aigateway.adapters.support.AbstractIT;
import com.explore.aigateway.core.cache.CachedResponse;
import com.explore.aigateway.core.cache.SemanticCache;
import com.explore.aigateway.core.invocation.TaskClass;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 4.10 on pgvector: an entry stored for one exact context is found by a near-identical question,
 * and only then. Context, model, embedding model, threshold and expiry each keep a near match out.
 * Uses the hashing embedder: these are behaviour tests, not a recall measurement (that is 4.11).
 */
@DisplayName("Semantic cache on pgvector (plan 4.10)")
class SemanticCacheIT extends AbstractIT {

    private static final HashingEmbeddingProvider EMBED = new HashingEmbeddingProvider();
    private static final BigDecimal THRESHOLD = new BigDecimal("0.90");
    private static PgVectorSemanticCache cache;
    private static JdbcClient jdbc;

    @BeforeAll
    static void setUp() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl(postgresJdbcUrl() + "&currentSchema=semantic_it");
        ds.setUser(postgresUsername());
        ds.setPassword(postgresPassword());
        Flyway.configure().dataSource(ds).schemas("semantic_it").load().migrate();
        cache = new PgVectorSemanticCache(ds, new DataSourceTransactionManager(ds), AesGcmCipher.ephemeral(), 40);
        jdbc = JdbcClient.create(ds);
    }

    static SemanticCache.Entry entry(String tenant, String context, String text, String answer, Instant expires) {
        return new SemanticCache.Entry(tenant, TaskClass.SUMMARY, "stub-echo", context, EMBED.model(), THRESHOLD, text,
                new CachedResponse(answer, "stub-echo", Instant.now()), EMBED.embed(text), expires);
    }

    static SemanticCache.Query query(String tenant, String context, String text) {
        return new SemanticCache.Query(tenant, TaskClass.SUMMARY, "stub-echo", context, EMBED.model(),
                EMBED.embed(text), THRESHOLD);
    }

    private static String context() {
        return UUID.randomUUID().toString().replace("-", "").repeat(2);
    }

    @Test
    @DisplayName("a near-identical question in the same context is a hit, with its similarity")
    void nearMatchHits() {
        String ctx = context();
        cache.store(entry("tenant-s", ctx, "summarise open breaks for account seven", "three breaks open",
                Instant.now().plus(Duration.ofMinutes(5))));

        var hit = cache.lookup(query("tenant-s", ctx, "Summarise the open breaks for account seven"));
        assertTrue(hit.isPresent());
        assertEquals("three breaks open", hit.get().response().output());
        assertTrue(hit.get().similarity().compareTo(THRESHOLD) >= 0);
    }

    @Test
    @DisplayName("a different question, a different context, or an expired entry is a miss")
    void missesStayMisses() {
        String ctx = context();
        cache.store(entry("tenant-s", ctx, "summarise open breaks for account seven", "a",
                Instant.now().plus(Duration.ofMinutes(5))));
        cache.store(entry("tenant-s", ctx, "summarise yesterday treasury movements", "b",
                Instant.now().minusSeconds(1)));

        assertFalse(cache.lookup(query("tenant-s", ctx, "list failed payment files for march")).isPresent(),
                "below the threshold");
        assertFalse(cache.lookup(query("tenant-s", context(), "summarise open breaks for account seven")).isPresent(),
                "same words, different system prompt or settings: the context digest differs");
        assertFalse(cache.lookup(query("tenant-s", ctx, "summarise yesterday treasury movements")).isPresent(),
                "expired");
    }

    @Test
    @DisplayName("entries are encrypted and minimised: neither column holds the plaintext")
    void entriesAreEncrypted() {
        String ctx = context();
        cache.store(entry("tenant-enc", ctx, "balance for ACC-9 is 812.40", "812.40 confirmed",
                Instant.now().plus(Duration.ofMinutes(5))));
        byte[] request = jdbc.sql("SELECT request_ciphertext FROM semantic_cache_entry WHERE prompt_checksum = :c")
                .param("c", ctx).query(byte[].class).single();
        byte[] response = jdbc.sql("SELECT response_ciphertext FROM semantic_cache_entry WHERE prompt_checksum = :c")
                .param("c", ctx).query(byte[].class).single();
        assertFalse(new String(request, StandardCharsets.ISO_8859_1).contains("812.40"));
        assertFalse(new String(response, StandardCharsets.ISO_8859_1).contains("812.40"));
    }

    @Test
    @DisplayName("without a transaction block iterative scan is not in effect, and the lookup refuses rather than lose recall")
    void lookupRefusesWhenIterativeScanIsNotInEffect() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl(postgresJdbcUrl() + "&currentSchema=semantic_it");
        ds.setUser(postgresUsername());
        ds.setPassword(postgresPassword());
        org.springframework.transaction.PlatformTransactionManager none =
                new org.springframework.transaction.PlatformTransactionManager() {
                    @Override
                    public org.springframework.transaction.TransactionStatus getTransaction(
                            org.springframework.transaction.TransactionDefinition definition) {
                        return new org.springframework.transaction.support.SimpleTransactionStatus();
                    }

                    @Override
                    public void commit(org.springframework.transaction.TransactionStatus status) {
                    }

                    @Override
                    public void rollback(org.springframework.transaction.TransactionStatus status) {
                    }
                };
        PgVectorSemanticCache broken = new PgVectorSemanticCache(ds, none, AesGcmCipher.ephemeral(), 40);

        var e = org.junit.jupiter.api.Assertions.assertThrows(com.explore.aigateway.core.cache.CacheUnavailableException.class,
                () -> broken.lookup(query("tenant-s", context(), "any question")));
        assertTrue(e.getMessage().contains("iterative_scan"), e.getMessage());
    }

    @Test
    @DisplayName("purge removes the tenant's entries only")
    void purge() {
        String ctx = context();
        cache.store(entry("tenant-purge", ctx, "q one", "a", Instant.now().plus(Duration.ofMinutes(5))));
        cache.store(entry("tenant-keep", ctx, "q one", "b", Instant.now().plus(Duration.ofMinutes(5))));
        assertEquals(1, cache.purgeTenant("tenant-purge"));
        assertTrue(cache.lookup(query("tenant-keep", ctx, "q one")).isPresent());
    }
}

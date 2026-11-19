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
import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * RELEASE-BLOCKING (plan 4.10; SCHEMA_DESIGN.md section 9). A query in tenant A's context cannot
 * return tenant B's entry, even when B's entries are the nearest neighbours by a wide margin. And A
 * still finds its own entry in that situation: a filter applied after the nearest-neighbour search
 * would return nothing here, which is the false miss this test also guards against.
 * <p>
 * The HNSW path is forced: this schema drops the b-tree tenant index and disables sequential scans,
 * so the planner cannot answer with an exact filter plus a sort, which would hide a post-filter. With
 * {@code hnsw.iterative_scan} switched off the first test fails (verified when this test was written):
 * the graph search returns B's rows only, the filter removes them, and A gets a false miss.
 */
@DisplayName("Vector tenant isolation (plan 4.10, release-blocking)")
class VectorTenantIsolationIT extends AbstractIT {

    private static final HashingEmbeddingProvider EMBED = new HashingEmbeddingProvider();
    private static final String CONTEXT = "c".repeat(64);
    private static final String QUESTION = "summarise unmatched card settlements for merchant nine";
    private static PgVectorSemanticCache cache;

    @BeforeAll
    static void setUp() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl(postgresJdbcUrl() + "&currentSchema=vector_iso_it&options=-c%20enable_seqscan%3Doff");
        ds.setUser(postgresUsername());
        ds.setPassword(postgresPassword());
        Flyway.configure().dataSource(ds).schemas("vector_iso_it").load().migrate();
        JdbcClient.create(ds).sql("DROP INDEX vector_iso_it.idx_semantic_tenant").update();
        cache = new PgVectorSemanticCache(ds, new DataSourceTransactionManager(ds), AesGcmCipher.ephemeral(), 10);

        Instant expires = Instant.now().plus(Duration.ofHours(1));
        // Tenant B: 300 entries, all exact or near copies of the question, so B owns the whole
        // neighbourhood of the query vector, far more than ef_search = 10 candidates.
        for (int i = 0; i < 300; i++) {
            String text = i % 2 == 0 ? QUESTION : QUESTION + " please";
            cache.store(entry("tenant-b", text, "B's answer " + i, expires));
        }
        // Tenant A: one entry, similar but not identical, so it is farther than every B entry.
        cache.store(entry("tenant-a", "summarise unmatched card settlements for merchant nine today", "A's answer",
                expires));
        JdbcClient.create(ds).sql("ANALYZE semantic_cache_entry").update();
    }

    private static SemanticCache.Entry entry(String tenant, String text, String answer, Instant expires) {
        return new SemanticCache.Entry(tenant, TaskClass.SUMMARY, "stub-echo", CONTEXT, EMBED.model(),
                new BigDecimal("0.80"), text, new CachedResponse(answer, "stub-echo", Instant.now()), EMBED.embed(text),
                expires);
    }

    private static SemanticCache.Query query(String tenant) {
        return new SemanticCache.Query(tenant, TaskClass.SUMMARY, "stub-echo", CONTEXT, EMBED.model(),
                EMBED.embed(QUESTION), new BigDecimal("0.80"));
    }

    @Test
    @DisplayName("tenant A gets its own entry, never one of B's nearer entries")
    void ownEntryNeverForeign() {
        var hit = cache.lookup(query("tenant-a"));
        assertTrue(hit.isPresent(), "a post-filter would have found only B's rows and returned nothing");
        assertEquals("A's answer", hit.get().response().output());
    }

    @Test
    @DisplayName("a tenant with no entries gets nothing, although B's exact copies exist")
    void emptyTenantGetsNothing() {
        assertTrue(cache.lookup(query("tenant-c")).isEmpty());
    }

    @Test
    @DisplayName("tenant B gets its own exact copy")
    void ownerStillHits() {
        var hit = cache.lookup(query("tenant-b"));
        assertTrue(hit.isPresent());
        assertTrue(hit.get().response().output().startsWith("B's answer"));
    }
}

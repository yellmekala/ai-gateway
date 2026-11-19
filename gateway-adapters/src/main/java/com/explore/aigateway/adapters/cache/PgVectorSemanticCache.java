// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.cache;

import com.explore.aigateway.core.cache.CacheUnavailableException;
import com.explore.aigateway.core.cache.CachedResponse;
import com.explore.aigateway.core.cache.SemanticCache;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

/**
 * Semantic cache over pgvector, encrypted and tenant-filtered inside the query.
 * <p>
 * The tenant, task class, model, context digest and embedding model are all in the {@code WHERE}
 * clause of the nearest-neighbour query, before {@code ORDER BY}. Two settings make that filter
 * behave as written rather than as a post-filter:
 * <ul>
 *   <li>{@code hnsw.iterative_scan = strict_order}: pgvector 0.8+ keeps scanning the graph until
 *       enough rows pass the filter. Without it, an HNSW scan gathers {@code ef_search} candidates
 *       first and filters them afterwards, so a tenant whose neighbourhood is crowded by another
 *       tenant's entries gets a false miss.</li>
 *   <li>{@code hnsw.ef_search}: the runtime recall-versus-latency knob the 4.11 sweep measures.</li>
 * </ul>
 * Both are {@code SET LOCAL}, scoped to the lookup transaction. Ciphertext is bound to the entry id
 * plus tenant, so a row moved to another tenant does not decrypt.
 */
public final class PgVectorSemanticCache implements SemanticCache {

    private final JdbcClient jdbc;
    private final TransactionTemplate readTx;
    private final AesGcmCipher cipher;
    private final int efSearch;

    public PgVectorSemanticCache(DataSource dataSource, PlatformTransactionManager transactionManager,
                                 AesGcmCipher cipher, int efSearch) {
        this.jdbc = JdbcClient.create(dataSource);
        this.readTx = new TransactionTemplate(transactionManager);
        this.readTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.cipher = cipher;
        if (efSearch < 1 || efSearch > 1000) {
            throw new IllegalArgumentException("ef_search must be between 1 and 1000");
        }
        this.efSearch = efSearch;
    }

    private record Row(UUID id, byte[] response, double similarity) {
    }

    @Override
    public Optional<Hit> lookup(Query q) {
        try {
            Row row = readTx.execute(tx -> {
                jdbc.sql("SET LOCAL hnsw.ef_search = " + efSearch).update();
                jdbc.sql("SET LOCAL hnsw.iterative_scan = strict_order").update();
                // SET LOCAL does nothing outside a transaction block: Postgres only warns. The tenant
                // filter keeps its recall only if iterative scan is really on, so read it back on the
                // same connection rather than trust the framework to have opened a transaction.
                // current_setting(..., true) returns NULL for a setting this session never saw, where SHOW
                // would raise: pgvector registers its settings only once its library is loaded. Coalesced
                // so the answer is always a value, never a NULL for the row mapper to trip over.
                String effective = jdbc.sql("SELECT COALESCE(current_setting('hnsw.iterative_scan', true), '(unset)')")
                        .query(String.class).single();
                if (!"strict_order".equals(effective)) {
                    throw new CacheUnavailableException("hnsw.iterative_scan is not in effect (" + effective
                            + "): refusing a lookup whose tenant filter would lose recall", null);
                }
                return jdbc.sql("""
                                SELECT id, response_ciphertext,
                                       1 - (embedding OPERATOR(public.<=>) CAST(:q AS public.vector)) AS similarity
                                  FROM semantic_cache_entry
                                 WHERE tenant_id = :tenantId
                                   AND task_class = :taskClass
                                   AND model_key = :modelKey
                                   AND prompt_checksum = :context
                                   AND embedding_model = :embeddingModel
                                   AND expires_at > now()
                                 ORDER BY embedding OPERATOR(public.<=>) CAST(:q AS public.vector)
                                 LIMIT 1
                                """)
                        .param("q", literal(q.vector()))
                        .param("tenantId", q.tenantId())
                        .param("taskClass", q.taskClass().name())
                        .param("modelKey", q.modelKey())
                        .param("context", q.contextDigest())
                        .param("embeddingModel", q.embeddingModel())
                        .query((rs, n) -> new Row(rs.getObject("id", UUID.class), rs.getBytes("response_ciphertext"),
                                rs.getDouble("similarity")))
                        .optional()
                        .orElse(null);
            });
            if (row == null) {
                return Optional.empty();
            }
            BigDecimal similarity = BigDecimal.valueOf(row.similarity()).setScale(4, RoundingMode.HALF_EVEN);
            if (similarity.compareTo(q.threshold()) < 0) {
                return Optional.empty();
            }
            CachedResponse response = CachedResponseCodec.decode(cipher.decrypt(row.response(), aad(row.id(), q.tenantId())));
            jdbc.sql("UPDATE semantic_cache_entry SET hit_count = hit_count + 1 WHERE id = :id AND tenant_id = :t")
                    .param("id", row.id()).param("t", q.tenantId()).update();
            return Optional.of(new Hit(response, similarity));
        } catch (DataAccessException e) {
            throw new CacheUnavailableException("semantic lookup failed: " + e.getClass().getSimpleName(), e);
        } catch (GeneralSecurityException e) {
            throw new CacheUnavailableException("semantic entry failed authentication", e);
        }
    }

    @Override
    public void store(Entry e) {
        UUID id = UUID.randomUUID();
        try {
            jdbc.sql("""
                            INSERT INTO semantic_cache_entry (id, tenant_id, task_class, model_key, prompt_checksum,
                                   embedding_model, similarity_threshold, request_ciphertext, response_ciphertext,
                                   embedding, created_at, expires_at)
                            VALUES (:id, :tenantId, :taskClass, :modelKey, :context, :embeddingModel, :threshold,
                                    :request, :response, CAST(:vector AS public.vector), :createdAt, :expiresAt)
                            """)
                    .param("id", id)
                    .param("tenantId", e.tenantId())
                    .param("taskClass", e.taskClass().name())
                    .param("modelKey", e.modelKey())
                    .param("context", e.contextDigest())
                    .param("embeddingModel", e.embeddingModel())
                    .param("threshold", e.threshold())
                    .param("request", cipher.encrypt(e.requestText().getBytes(StandardCharsets.UTF_8), aad(id, e.tenantId())))
                    .param("response", cipher.encrypt(CachedResponseCodec.encode(e.response()), aad(id, e.tenantId())))
                    .param("vector", literal(e.vector()))
                    .param("createdAt", e.response().createdAt().atOffset(ZoneOffset.UTC))
                    .param("expiresAt", e.expiresAt().atOffset(ZoneOffset.UTC))
                    .update();
        } catch (DataAccessException ex) {
            throw new CacheUnavailableException("semantic store failed: " + ex.getClass().getSimpleName(), ex);
        }
    }

    @Override
    public long purgeTenant(String tenantId) {
        return jdbc.sql("DELETE FROM semantic_cache_entry WHERE tenant_id = :t").param("t", tenantId).update();
    }

    /** Expired entries are dropped by the reconciler's schedule. */
    public int deleteExpired(Instant now) {
        return jdbc.sql("DELETE FROM semantic_cache_entry WHERE expires_at <= :now")
                .param("now", now.atOffset(ZoneOffset.UTC)).update();
    }

    private static String aad(UUID id, String tenantId) {
        return "semantic:" + tenantId + ":" + id;
    }

    static String literal(float[] v) {
        StringBuilder b = new StringBuilder(v.length * 10).append('[');
        for (int i = 0; i < v.length; i++) {
            if (i > 0) {
                b.append(',');
            }
            b.append(v[i]);
        }
        return b.append(']').toString();
    }
}

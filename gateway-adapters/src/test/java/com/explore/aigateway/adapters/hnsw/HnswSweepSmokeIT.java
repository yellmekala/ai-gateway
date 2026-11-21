// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.hnsw;

import com.explore.aigateway.adapters.embedding.HashingEmbeddingProvider;
import com.explore.aigateway.adapters.support.AbstractIT;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The sweep harness on a small synthetic corpus, in the normal build. It does not produce a result
 * worth publishing (the hashing embedder is not a semantic model); it keeps the harness honest. A bug
 * in the ground truth or the recall arithmetic would silently invalidate every published number, so
 * the properties that must hold are checked here where they are cheap to check.
 */
@DisplayName("HNSW sweep harness, small run (plan 4.11)")
class HnswSweepSmokeIT extends AbstractIT {

    @Test
    @DisplayName("ground truth and recall arithmetic: a wide search is near-exact, and iterative scan returns more")
    void harnessIsSound() throws SQLException {
        HashingEmbeddingProvider embedder = new HashingEmbeddingProvider();
        List<SweepCorpus.Item> corpus = SweepCorpus.corpus(1200, 7L);
        List<SweepCorpus.Query> queries = SweepCorpus.queries(corpus, 40, 8L);

        Random random = new Random(9L);
        int[] tenant = new int[queries.size()];
        int[] group = new int[queries.size()];
        for (int i = 0; i < queries.size(); i++) {
            int source = queries.get(i).sourceIndex();
            tenant[i] = source >= 0 ? HnswSweep.tenantOf(source) : random.nextInt(HnswSweep.TENANTS);
            group[i] = source >= 0 ? HnswSweep.groupOf(source) : random.nextInt(HnswSweep.GROUPS);
        }
        List<float[]> corpusVectors = new ArrayList<>();
        corpus.forEach(i -> corpusVectors.add(embedder.embed(i.text())));
        List<float[]> queryVectors = new ArrayList<>();
        queries.forEach(q -> queryVectors.add(embedder.embed(q.text())));

        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl(postgresJdbcUrl());
        ds.setUser(postgresUsername());
        ds.setPassword(postgresPassword());
        ds.setPrepareThreshold(0);

        HnswSweep.Config small = new HnswSweep.Config(8, 32);
        HnswSweep.Config wider = new HnswSweep.Config(16, 32);
        HnswSweep.Results results = HnswSweep.run(ds,
                new HnswSweep.Data(corpusVectors, queryVectors, tenant, group),
                new HnswSweep.Grid(List.of(small, wider), new int[]{10, 40, 800}, wider, new int[]{40, 400}, 5, 1),
                line -> { });

        assertEquals(6, results.unfiltered().size());
        for (HnswSweep.Point p : results.unfiltered()) {
            assertTrue(p.recall1() >= 0 && p.recall1() <= 1 && p.recallK() >= 0 && p.recallK() <= 1);
            assertTrue(p.p50Ms() > 0 && p.p95Ms() >= p.p50Ms());
        }
        for (HnswSweep.Config config : List.of(small, wider)) {
            HnswSweep.Point widest = results.unfiltered().stream()
                    .filter(p -> p.config().equals(config) && p.efSearch() == 800).findFirst().orElseThrow();
            assertTrue(widest.recall1() >= 0.95, "ef_search 800 over 1,200 vectors is near-exact, got " + widest.recall1());
        }

        // Without iterative scan a filter applied after the graph search leaves few rows; with it the
        // scan continues until it has enough.
        double off = returned(results, "10%", "off", 40);
        double strict = returned(results, "10%", "strict_order", 40);
        assertTrue(strict >= off, "iterative scan returned " + strict + " rows against " + off);
        assertTrue(strict >= HnswSweep.K - 0.5, "strict_order fills the result: " + strict);

        assertEquals(2, results.planner().size());
        assertTrue(results.planner().stream().allMatch(p -> !p.plan().isBlank()));
        String report = HnswSweep.markdown(results, "smoke");
        try {
            java.nio.file.Path out = java.nio.file.Path.of("target", "hnsw-sweep");
            java.nio.file.Files.createDirectories(out);
            java.nio.file.Files.writeString(out.resolve("smoke.md"), report);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        assertTrue(report.contains("## 1. Unfiltered") && report.contains("## 2. Filtered")
                && report.contains("## 3. What the planner chooses"));
    }

    private static double returned(HnswSweep.Results results, String selectivity, String mode, int ef) {
        return results.filtered().stream()
                .filter(p -> p.selectivity().equals(selectivity) && p.iterativeScan().equals(mode) && p.efSearch() == ef)
                .findFirst().orElseThrow().meanReturned();
    }
}

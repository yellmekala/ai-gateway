// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.hnsw;

import com.explore.aigateway.adapters.provider.openai.OpenAiEmbeddingProvider;
import com.explore.aigateway.adapters.provider.openai.OpenAiSettings;
import com.explore.aigateway.adapters.support.AbstractIT;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * PLAN 4.11. Publishes the HNSW recall-versus-latency table on real embeddings (docs/HNSW_SWEEP.md).
 * <p>
 * Opt-in: tagged {@code sweep} and excluded from the default build, because it embeds a corpus with
 * the real model (a paid call, once) and runs for minutes. The embedding is cached under the
 * git-ignored {@code private/hnsw/}, so a rerun costs nothing; with the cache present no key is
 * needed. Run:
 * <pre>
 * set -a &amp;&amp; . ./.env &amp;&amp; set +a        # first run only: loads OPENAI_API_KEY into this shell, never echoed
 * ./mvnw -B -ntp -pl gateway-adapters verify -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false \
 *        -Dit.test=HnswRecallEvalIT -Dit.excludedGroups=none
 * </pre>
 * Output: {@code gateway-adapters/target/hnsw-sweep/hnsw-sweep.md} and {@code .json}.
 */
@Tag("sweep")
@DisplayName("HNSW recall and latency sweep on real embeddings (plan 4.11, opt-in)")
class HnswRecallEvalIT extends AbstractIT {

    private static final int CORPUS = 10_000;
    private static final int QUERIES = 500;
    private static final long CORPUS_SEED = 20261109L;
    private static final long QUERY_SEED = 20261110L;
    private static final int BATCH = 100;
    /** List price of text-embedding-3-small per 1,000 tokens: configuration, not a measurement. */
    private static final String LIST_PRICE_PER_1K = "0.00002";

    @Test
    @DisplayName("sweep m, ef_construction and ef_search; then the tenant filter; then the planner")
    void sweep() throws Exception {
        List<SweepCorpus.Item> corpus = SweepCorpus.corpus(CORPUS, CORPUS_SEED);
        List<SweepCorpus.Query> queries = SweepCorpus.queries(corpus, QUERIES, QUERY_SEED);

        Path root = repositoryRoot();
        Path vectors = root.resolve("private/hnsw/te3small-n" + CORPUS + "-q" + QUERIES + "-s" + CORPUS_SEED + ".f32");
        Path meta = Path.of(vectors + ".meta.json");
        Map<String, Object> usage = new LinkedHashMap<>();

        List<float[]> all;
        if (Files.exists(vectors) && Files.exists(meta)) {
            all = VectorFile.read(vectors);
            usage = new ObjectMapper().readValue(meta.toFile(), LinkedHashMap.class);
            System.out.println("[sweep] using cached embeddings: " + vectors.getFileName());
        } else {
            String key = System.getenv("OPENAI_API_KEY");
            Assumptions.assumeTrue(key != null && !key.isBlank(),
                    "no cached embeddings and OPENAI_API_KEY is not set; the first run embeds the corpus (paid)");
            List<String> texts = new ArrayList<>();
            corpus.forEach(i -> texts.add(i.text()));
            queries.forEach(q -> texts.add(q.text()));
            OpenAiEmbeddingProvider provider = new OpenAiEmbeddingProvider(
                    new OpenAiSettings("https://api.openai.com", key, Duration.ofSeconds(5), Duration.ofSeconds(60)));
            all = new ArrayList<>();
            long tokens = 0;
            for (int from = 0; from < texts.size(); from += BATCH) {
                OpenAiEmbeddingProvider.Batch batch = provider.embedBatch(
                        texts.subList(from, Math.min(from + BATCH, texts.size())));
                all.addAll(batch.vectors());
                tokens += batch.promptTokens();
            }
            assertEquals(texts.size(), all.size());
            VectorFile.write(vectors, all);
            usage.put("model", OpenAiEmbeddingProvider.MODEL);
            usage.put("texts", texts.size());
            usage.put("promptTokens", tokens);
            new ObjectMapper().writeValue(meta.toFile(), usage);
            System.out.println("[sweep] embedded " + texts.size() + " texts, " + tokens + " prompt tokens reported");
        }
        assertEquals(CORPUS + QUERIES, all.size());

        List<float[]> corpusVectors = all.subList(0, CORPUS);
        List<float[]> queryVectors = all.subList(CORPUS, CORPUS + QUERIES);
        Random random = new Random(QUERY_SEED);
        int[] tenant = new int[QUERIES];
        int[] group = new int[QUERIES];
        for (int i = 0; i < QUERIES; i++) {
            int source = queries.get(i).sourceIndex();
            // A paraphrase belongs to the tenant and group of the request it paraphrases: the tenant
            // asking again. A fresh query belongs to a random one.
            tenant[i] = source >= 0 ? HnswSweep.tenantOf(source) : random.nextInt(HnswSweep.TENANTS);
            group[i] = source >= 0 ? HnswSweep.groupOf(source) : random.nextInt(HnswSweep.GROUPS);
        }

        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl(postgresJdbcUrl());
        ds.setUser(postgresUsername());
        ds.setPassword(postgresPassword());
        // Always plan with the bound values, so each query is planned for its own tenant.
        ds.setPrepareThreshold(0);

        List<HnswSweep.Config> configs = new ArrayList<>();
        for (int efConstruction : new int[]{64, 200}) {
            for (int m : new int[]{8, 16, 32}) {
                configs.add(new HnswSweep.Config(m, efConstruction));
            }
        }
        HnswSweep.Grid grid = new HnswSweep.Grid(configs, new int[]{5, 10, 20, 40, 80, 160, 320},
                new HnswSweep.Config(16, 64), new int[]{40, 100, 200, 400}, 50, 3);

        HnswSweep.Results results = HnswSweep.run(ds,
                new HnswSweep.Data(corpusVectors, queryVectors, tenant, group), grid,
                line -> System.out.println("[sweep] " + line));
        assertFalse(results.unfiltered().isEmpty());

        StringBuilder md = new StringBuilder(HnswSweep.markdown(results, "HNSW sweep: raw output"));
        md.append("\n## Corpus\n\n");
        md.append("Synthetic requests rendered from ").append("19 templates with random slot values; every name is invented.\n");
        md.append("Embedded with `").append(usage.get("model")).append("` (").append(usage.get("texts"))
                .append(" texts; ").append(usage.get("promptTokens")).append(" prompt tokens as reported by the provider). ")
                .append("At the list price of ").append(LIST_PRICE_PER_1K)
                .append(" USD per 1,000 tokens (configuration, not a measurement) that is ")
                .append(new java.math.BigDecimal(String.valueOf(usage.get("promptTokens")))
                        .multiply(new java.math.BigDecimal(LIST_PRICE_PER_1K)).divide(new java.math.BigDecimal(1000))
                        .setScale(6, java.math.RoundingMode.HALF_EVEN).toPlainString())
                .append(" USD.\n\nSamples:\n\n");
        for (int i = 0; i < 4; i++) {
            md.append("- stored: ").append(corpus.get(i).text()).append('\n');
        }
        for (int i = 0; i < 4; i++) {
            md.append("- query (").append(queries.get(i).sourceIndex() >= 0 ? "paraphrase" : "fresh").append("): ")
                    .append(queries.get(i).text()).append('\n');
        }

        Path out = Path.of("target", "hnsw-sweep");
        Files.createDirectories(out);
        Files.writeString(out.resolve("hnsw-sweep.md"), md.toString());
        new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(out.resolve("hnsw-sweep.json").toFile(), results);
    }

    private static Path repositoryRoot() throws IOException {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null) {
            if (Files.exists(dir.resolve("docs/IMPLEMENTATION_PLAN.md"))) {
                return dir;
            }
            dir = dir.getParent();
        }
        throw new IOException("repository root not found from " + Path.of("").toAbsolutePath());
    }
}

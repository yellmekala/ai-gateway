// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.hnsw;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * PLAN 4.10 / ADR-5, measured: at a given similarity threshold, how often does a semantic cache return
 * the answer to a <i>different</i> question?
 * <p>
 * The HNSW sweep says how well the index finds the nearest neighbour. This asks whether the nearest
 * neighbour is the right one to answer with. For every query the exact nearest stored request is
 * found by brute force (no index, so no approximation), and it is correct only if it is the same
 * question: same intent and same slot values, in whatever phrasing. Anything else above the threshold
 * is a wrong answer served from cache.
 * <p>
 * Opt-in, tagged {@code sweep}, and needs the cached embeddings the HNSW sweep writes under
 * {@code private/hnsw/}. No database, no key, no spend. Output:
 * {@code gateway-adapters/target/hnsw-sweep/threshold-analysis.md}.
 */
@Tag("sweep")
@DisplayName("Semantic cache: wrong answers by similarity threshold (plan 4.10, opt-in)")
class SemanticThresholdEvalIT {

    private static final int CORPUS = 10_000;
    private static final int QUERIES = 500;
    private static final long CORPUS_SEED = 20261109L;
    private static final long QUERY_SEED = 20261110L;
    private static final double[] THRESHOLDS = {0.80, 0.85, 0.90, 0.92, 0.94, 0.95, 0.96, 0.97, 0.98, 0.99};

    @Test
    @DisplayName("hits, correct hits and wrong hits at each threshold, and which kinds of question go wrong")
    void thresholdAnalysis() throws IOException {
        Path vectors = repositoryRoot().resolve("private/hnsw/te3small-n" + CORPUS + "-q" + QUERIES + "-s"
                + CORPUS_SEED + ".f32");
        Assumptions.assumeTrue(Files.exists(vectors), "run HnswRecallEvalIT once first: it caches the embeddings");

        List<SweepCorpus.Item> corpus = SweepCorpus.corpus(CORPUS, CORPUS_SEED);
        List<SweepCorpus.Query> queries = SweepCorpus.queries(corpus, QUERIES, QUERY_SEED);
        List<float[]> all = VectorFile.read(vectors);
        assertEquals(CORPUS + QUERIES, all.size());

        double[] bestSim = new double[QUERIES];
        boolean[] correct = new boolean[QUERIES];
        int[] nearest = new int[QUERIES];
        for (int q = 0; q < QUERIES; q++) {
            float[] qv = all.get(CORPUS + q);
            double best = -2;
            int bestIndex = -1;
            for (int i = 0; i < CORPUS; i++) {
                double sim = cosine(qv, all.get(i));
                if (sim > best) {
                    best = sim;
                    bestIndex = i;
                }
            }
            bestSim[q] = best;
            nearest[q] = bestIndex;
            correct[q] = SweepCorpus.sameQuestion(corpus.get(bestIndex), queries.get(q));
        }

        long paraphrases = queries.stream().filter(q -> q.sourceIndex() >= 0).count();
        StringBuilder md = new StringBuilder("# Semantic cache: wrong answers by similarity threshold\n\n");
        md.append(QUERIES).append(" queries (").append(paraphrases).append(" paraphrases of a stored request, ")
                .append(QUERIES - paraphrases).append(" fresh questions) against ").append(CORPUS)
                .append(" stored requests, exact nearest neighbour by brute force. A hit is **correct** only if the "
                        + "nearest stored request is the same question: same intent, same slot values.\n\n");
        md.append("| threshold | hits | correct | wrong | wrong share of hits | paraphrases answered correctly |\n")
                .append("|---|---|---|---|---|---|\n");
        for (double t : THRESHOLDS) {
            int hits = 0;
            int right = 0;
            int paraphraseRight = 0;
            for (int q = 0; q < QUERIES; q++) {
                if (bestSim[q] >= t) {
                    hits++;
                    if (correct[q]) {
                        right++;
                        if (queries.get(q).sourceIndex() >= 0) {
                            paraphraseRight++;
                        }
                    }
                }
            }
            md.append(String.format(Locale.ROOT, "| %.2f | %d (%.1f%%) | %d | %d | %s | %d of %d (%.1f%%) |%n", t, hits,
                    100.0 * hits / QUERIES, right, hits - right,
                    hits == 0 ? "n/a" : String.format(Locale.ROOT, "%.1f%%", 100.0 * (hits - right) / hits),
                    paraphraseRight, paraphrases, 100.0 * paraphraseRight / paraphrases));
        }

        md.append("\n## Similarity of correct hits against wrong ones\n\n");
        md.append("| | count | min | p10 | median | p90 | max |\n|---|---|---|---|---|---|---|\n");
        md.append(quantiles("nearest request is the same question", bestSim, correct, true));
        md.append(quantiles("nearest request is a different question", bestSim, correct, false));

        // What a threshold would have to admit: a paraphrase against the very request it paraphrases.
        double[] ownSource = java.util.stream.IntStream.range(0, QUERIES)
                .filter(q -> queries.get(q).sourceIndex() >= 0)
                .mapToDouble(q -> cosine(all.get(CORPUS + q), all.get(queries.get(q).sourceIndex()))).sorted()
                .toArray();
        md.append("\n## What a threshold would have to separate\n\n");
        md.append("A paraphrase has to be admitted; a different question phrased the same way has to be refused. "
                + "If the two similarity ranges overlap, no threshold does both.\n\n");
        md.append("| | count | min | p10 | median | p90 | max |\n|---|---|---|---|---|---|---|\n");
        md.append(String.format(Locale.ROOT,
                "| paraphrase against its own source (should be a hit) | %d | %.3f | %.3f | %.3f | %.3f | %.3f |%n",
                ownSource.length, ownSource[0], at(ownSource, 0.10), at(ownSource, 0.50), at(ownSource, 0.90),
                ownSource[ownSource.length - 1]));
        md.append(quantiles("query against the nearest stored request when that is a different question (must not be a hit)",
                bestSim, correct, false));

        md.append("\n## Examples\n\n");
        md.append("The first six paraphrase queries whose nearest stored request is a different question.\n\n");
        int shown = 0;
        for (int q = 0; q < QUERIES && shown < 6; q++) {
            if (queries.get(q).sourceIndex() < 0 || correct[q]) {
                continue;
            }
            SweepCorpus.Item source = corpus.get(queries.get(q).sourceIndex());
            md.append("- **query:** ").append(queries.get(q).text()).append('\n');
            md.append(String.format(Locale.ROOT, "  - the same question, other wording: %s (similarity %.3f)%n",
                    source.text(), cosine(all.get(CORPUS + q), all.get(queries.get(q).sourceIndex()))));
            md.append(String.format(Locale.ROOT, "  - nearest stored request: %s (similarity %.3f)%n",
                    corpus.get(nearest[q]).text(), bestSim[q]));
            shown++;
        }

        md.append("\n## Which kinds of request go wrong at 0.95\n\n");
        md.append("| intent | queries | answered at 0.95 | wrong |\n|---|---|---|---|\n");
        int[] total = new int[SweepCorpus.intentCount()];
        int[] answered = new int[SweepCorpus.intentCount()];
        int[] wrong = new int[SweepCorpus.intentCount()];
        for (int q = 0; q < QUERIES; q++) {
            int intent = queries.get(q).intent();
            total[intent]++;
            if (bestSim[q] >= 0.95) {
                answered[intent]++;
                if (!correct[q]) {
                    wrong[intent]++;
                }
            }
        }
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < total.length; i++) {
            order.add(i);
        }
        order.sort((a, b) -> Integer.compare(wrong[b], wrong[a]));
        for (int i : order) {
            md.append(String.format(Locale.ROOT, "| %s | %d | %d | %d |%n", SweepCorpus.intentName(i), total[i],
                    answered[i], wrong[i]));
        }

        Path out = Path.of("target", "hnsw-sweep");
        Files.createDirectories(out);
        Files.writeString(out.resolve("threshold-analysis.md"), md.toString());
    }

    private static String quantiles(String label, double[] sim, boolean[] correct, boolean wanted) {
        double[] values = java.util.stream.IntStream.range(0, sim.length).filter(i -> correct[i] == wanted)
                .mapToDouble(i -> sim[i]).sorted().toArray();
        if (values.length == 0) {
            return "| " + label + " | 0 | | | | | |\n";
        }
        return String.format(Locale.ROOT, "| %s | %d | %.3f | %.3f | %.3f | %.3f | %.3f |%n", label, values.length,
                values[0], at(values, 0.10), at(values, 0.50), at(values, 0.90), values[values.length - 1]);
    }

    private static double at(double[] sorted, double p) {
        return sorted[Math.min(sorted.length - 1, (int) Math.floor(p * sorted.length))];
    }

    private static double cosine(float[] a, float[] b) {
        double dot = 0;
        double na = 0;
        double nb = 0;
        for (int i = 0; i < a.length; i++) {
            dot += (double) a[i] * b[i];
            na += (double) a[i] * a[i];
            nb += (double) b[i] * b[i];
        }
        return dot / Math.sqrt(na * nb);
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

// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.eval.retrieval;

import com.explore.aigateway.core.cache.EmbeddingProvider;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Phase 14.2 (ADR-23): measures an embedding model on a fixed question set, the way the semantic cache uses it.
 * <p>
 * Two measurements, both deterministic for a given model:
 * <ol>
 *   <li><b>Retrieval</b>: each paraphrase is ranked against every group's canonical question by cosine
 *       similarity. Recall@1, recall@3 and mean reciprocal rank.</li>
 *   <li><b>Threshold sweep</b>: at each threshold, a paraphrase at or above it against its own canonical is a
 *       correct cache hit; a distractor at or above it against the canonical it imitates is a <em>wrong answer
 *       served</em>. The chosen threshold is the lowest with zero wrong answers: a semantic cache that serves
 *       the wrong answer is the failure that matters, a miss only costs a provider call.</li>
 * </ol>
 * Each report states the model, so a "before" (the current embedding model) and an "after" (a fine-tuned one)
 * are compared on the same set at the configured threshold and at each one's chosen threshold.
 * <p>
 * This is the harness. A figure means something only for a real model on a real corpus; see ADR-23.
 */
public final class RetrievalHarness {

    public record ThresholdPoint(BigDecimal threshold, int correctHits, int paraphrases, int wrongHits,
                                 int distractors, BigDecimal hitRate, BigDecimal wrongHitRate) {
    }

    public record Report(String model, String setName, int setVersion, BigDecimal recallAt1, BigDecimal recallAt3,
                         BigDecimal mrr, List<ThresholdPoint> sweep, ThresholdPoint atConfigured,
                         ThresholdPoint atChosen, boolean chosenIsSafe) {

        /** A plain-text table, for the evidence file. */
        public String render() {
            StringBuilder b = new StringBuilder();
            b.append("model=").append(model).append(" set=").append(setName).append(" v").append(setVersion)
                    .append('\n')
                    .append("recall@1=").append(recallAt1).append(" recall@3=").append(recallAt3)
                    .append(" mrr=").append(mrr).append('\n')
                    .append("threshold  correct-hits  wrong-hits  hit-rate  wrong-hit-rate\n");
            for (ThresholdPoint p : sweep) {
                b.append(String.format("%-10s %5d/%-6d %5d/%-5d %-9s %s%n", p.threshold(), p.correctHits(),
                        p.paraphrases(), p.wrongHits(), p.distractors(), p.hitRate(), p.wrongHitRate()));
            }
            b.append("configured ").append(atConfigured.threshold()).append(": hit-rate ").append(atConfigured.hitRate())
                    .append(", wrong-hit-rate ").append(atConfigured.wrongHitRate()).append('\n')
                    .append("chosen     ").append(atChosen.threshold()).append(": hit-rate ").append(atChosen.hitRate())
                    .append(", wrong-hit-rate ").append(atChosen.wrongHitRate())
                    .append(chosenIsSafe ? "" : "  (NO threshold in the sweep served zero wrong answers)").append('\n');
            return b.toString();
        }
    }

    private RetrievalHarness() {
    }

    public static Report measure(RetrievalQuestionSet set, EmbeddingProvider model, BigDecimal configured,
                                 List<BigDecimal> sweep) {
        if (sweep.isEmpty()) {
            throw new IllegalArgumentException("a sweep needs at least one threshold");
        }
        Map<String, float[]> cache = new HashMap<>();
        java.util.function.Function<String, float[]> embed = t -> cache.computeIfAbsent(t, model::embed);

        // 1. Retrieval: every paraphrase against every canonical.
        int queries = 0;
        int top1 = 0;
        int top3 = 0;
        double reciprocal = 0;
        for (RetrievalQuestionSet.Group g : set.groups()) {
            for (String p : g.paraphrases()) {
                queries++;
                float[] q = embed.apply(p);
                List<RetrievalQuestionSet.Group> ranked = new ArrayList<>(set.groups());
                ranked.sort(Comparator.comparingDouble(
                        (RetrievalQuestionSet.Group c) -> cosine(q, embed.apply(c.canonical()))).reversed());
                int rank = ranked.indexOf(g) + 1;
                top1 += rank == 1 ? 1 : 0;
                top3 += rank <= 3 ? 1 : 0;
                reciprocal += 1.0 / rank;
            }
        }

        // 2. Similarities used by the sweep, computed once.
        List<Double> paraphraseSims = new ArrayList<>();
        List<Double> distractorSims = new ArrayList<>();
        for (RetrievalQuestionSet.Group g : set.groups()) {
            float[] canonical = embed.apply(g.canonical());
            g.paraphrases().forEach(p -> paraphraseSims.add(cosine(embed.apply(p), canonical)));
            g.distractors().forEach(d -> distractorSims.add(cosine(embed.apply(d), canonical)));
        }

        List<ThresholdPoint> points = new ArrayList<>();
        for (BigDecimal t : sweep.stream().sorted().toList()) {
            points.add(point(t, paraphraseSims, distractorSims));
        }
        ThresholdPoint chosen = points.stream().filter(p -> p.wrongHits() == 0).findFirst().orElse(null);
        boolean safe = chosen != null;
        if (!safe) {
            chosen = points.get(points.size() - 1);
        }
        return new Report(model.model(), set.name(), set.version(), ratio(top1, queries), ratio(top3, queries),
                BigDecimal.valueOf(reciprocal / queries).setScale(4, RoundingMode.DOWN), List.copyOf(points),
                point(configured, paraphraseSims, distractorSims), chosen, safe);
    }

    private static ThresholdPoint point(BigDecimal t, List<Double> paraphraseSims, List<Double> distractorSims) {
        double threshold = t.doubleValue();
        int correct = (int) paraphraseSims.stream().filter(s -> s >= threshold).count();
        int wrong = (int) distractorSims.stream().filter(s -> s >= threshold).count();
        return new ThresholdPoint(t, correct, paraphraseSims.size(), wrong, distractorSims.size(),
                ratio(correct, paraphraseSims.size()), ratio(wrong, distractorSims.size()));
    }

    private static BigDecimal ratio(int n, int d) {
        return d == 0 ? BigDecimal.ZERO.setScale(4)
                : BigDecimal.valueOf(n).divide(BigDecimal.valueOf(d), 4, RoundingMode.DOWN);
    }

    static double cosine(float[] a, float[] b) {
        double dot = 0;
        double na = 0;
        double nb = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            na += a[i] * a[i];
            nb += b[i] * b[i];
        }
        return na == 0 || nb == 0 ? 0 : dot / (Math.sqrt(na) * Math.sqrt(nb));
    }
}

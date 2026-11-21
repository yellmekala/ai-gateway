// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.eval.retrieval;

import com.explore.aigateway.core.cache.EmbeddingProvider;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 14.2 (ADR-23): the retrieval harness, tested with stand-in embedders. These tests prove the harness measures
 * what it says; they do not measure a model. The report it writes is labelled as such.
 */
@DisplayName("Embedding retrieval harness (14.2)")
class RetrievalHarnessTest {

    static final String SET = "/retrieval/recon-questions/v1.json";
    static final BigDecimal CONFIGURED = new BigDecimal("0.95"); // gateway.cache.semantic.default-threshold
    static final List<BigDecimal> SWEEP = IntStream.rangeClosed(10, 19)
            .mapToObj(i -> new BigDecimal(i * 5).movePointLeft(2)).toList(); // 0.50 .. 0.95

    @Test
    void theFixedSetLoadsAndIsWellFormed() {
        RetrievalQuestionSet set = RetrievalQuestionSet.load(SET);
        assertEquals("recon-questions", set.name());
        assertEquals(10, set.groups().size());
        set.groups().forEach(g -> {
            assertEquals(3, g.paraphrases().size(), g.id());
            assertEquals(2, g.distractors().size(), g.id());
        });
    }

    @Test
    void aPerfectEmbedderScoresPerfectly() {
        // Maps each text to its group's axis: paraphrases equal the canonical, distractors are orthogonal.
        RetrievalQuestionSet set = RetrievalQuestionSet.load(SET);
        EmbeddingProvider oracle = new EmbeddingProvider() {
            @Override
            public String model() {
                return "oracle";
            }

            @Override
            public float[] embed(String text) {
                float[] v = new float[DIMENSIONS];
                for (int i = 0; i < set.groups().size(); i++) {
                    RetrievalQuestionSet.Group g = set.groups().get(i);
                    if (g.canonical().equals(text) || g.paraphrases().contains(text)) {
                        v[i] = 1;
                        return v;
                    }
                }
                v[DIMENSIONS - 1 - Math.floorMod(text.hashCode(), 500)] = 1;
                return v;
            }
        };
        RetrievalHarness.Report r = RetrievalHarness.measure(set, oracle, CONFIGURED, SWEEP);
        assertEquals(0, BigDecimal.ONE.compareTo(r.recallAt1()));
        assertEquals(0, BigDecimal.ONE.compareTo(r.mrr()));
        assertTrue(r.chosenIsSafe());
        assertEquals(0, r.atConfigured().wrongHits());
        assertEquals(30, r.atConfigured().correctHits());
        assertEquals(new BigDecimal("0.50"), r.atChosen().threshold()); // lowest threshold, still no wrong answer
    }

    @Test
    void anEmbedderThatSeesEverythingAsTheSameIsCaughtServingWrongAnswers() {
        EmbeddingProvider constant = new EmbeddingProvider() {
            @Override
            public String model() {
                return "constant";
            }

            @Override
            public float[] embed(String text) {
                float[] v = new float[DIMENSIONS];
                v[0] = 1;
                return v;
            }
        };
        RetrievalHarness.Report r = RetrievalHarness.measure(RetrievalQuestionSet.load(SET), constant, CONFIGURED, SWEEP);
        assertFalse(r.chosenIsSafe());
        assertEquals(20, r.atConfigured().wrongHits());
        assertTrue(r.render().contains("NO threshold in the sweep served zero wrong answers"));
    }

    @Test
    void theHarnessTellsTwoEmbeddersApartAndWritesTheReport() throws IOException {
        RetrievalQuestionSet set = RetrievalQuestionSet.load(SET);
        RetrievalHarness.Report before = RetrievalHarness.measure(set, StandInEmbedders.lexical(), CONFIGURED, SWEEP);
        RetrievalHarness.Report after = RetrievalHarness.measure(set, StandInEmbedders.folded(), CONFIGURED, SWEEP);

        assertTrue(after.mrr().compareTo(before.mrr()) >= 0, "folding synonyms cannot make ranking worse here");
        assertTrue(after.atChosen().hitRate().compareTo(before.atChosen().hitRate()) >= 0
                || !before.chosenIsSafe());

        String report = """
                # 14.2 retrieval harness self-test. STAND-IN EMBEDDERS, NOT MODELS.
                # These figures show the harness can tell two embedders apart. They describe no real model and
                # are never quoted as a result. A real before/after needs the gateway's embedding model and a
                # fine-tuned one on a real corpus (ADR-23).
                """ + "\n## before\n" + before.render() + "\n## after\n" + after.render();
        Path out = Path.of("target", "retrieval-report.txt");
        Files.createDirectories(out.getParent());
        Files.writeString(out, report);
        assertTrue(Files.size(out) > 200);
    }

    @Test
    void setsRefuseDuplicatesAndSingleGroups() {
        RetrievalQuestionSet.Group a = new RetrievalQuestionSet.Group("a", "q1", List.of("p1"), List.of());
        assertThrows(IllegalArgumentException.class, () -> new RetrievalQuestionSet("s", 1, List.of(a)));
        assertThrows(IllegalArgumentException.class, () -> new RetrievalQuestionSet("s", 1, List.of(a,
                new RetrievalQuestionSet.Group("b", "q1", List.of("p2"), List.of()))));
        assertThrows(IllegalArgumentException.class,
                () -> new RetrievalQuestionSet.Group("c", "q", List.of(), List.of()));
    }
}

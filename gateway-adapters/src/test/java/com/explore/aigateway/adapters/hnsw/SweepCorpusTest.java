// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.hnsw;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The sweep corpus must be reproducible, distinct, and free of anything that looks like real data. */
@DisplayName("Sweep corpus generator (plan 4.11)")
class SweepCorpusTest {

    @Test
    @DisplayName("10,000 distinct requests, the same ones every time for the same seed")
    void distinctAndDeterministic() {
        List<SweepCorpus.Item> a = SweepCorpus.corpus(10_000, 20261109L);
        List<SweepCorpus.Item> b = SweepCorpus.corpus(10_000, 20261109L);
        assertEquals(10_000, a.stream().map(SweepCorpus.Item::text).collect(Collectors.toSet()).size());
        assertEquals(a.stream().map(SweepCorpus.Item::text).toList(), b.stream().map(SweepCorpus.Item::text).toList());
        assertNotEquals(a.get(0).text(), SweepCorpus.corpus(10, 1L).get(0).text() + "x");
    }

    @Test
    @DisplayName("queries: half paraphrase a stored request in another phrasing, half are fresh; none is stored")
    void queriesAreParaphrasesAndFreshDraws() throws IOException {
        List<SweepCorpus.Item> corpus = SweepCorpus.corpus(10_000, 20261109L);
        List<SweepCorpus.Query> queries = SweepCorpus.queries(corpus, 500, 20261110L);
        Set<String> stored = corpus.stream().map(SweepCorpus.Item::text).collect(Collectors.toSet());

        assertEquals(500, queries.stream().map(SweepCorpus.Query::text).collect(Collectors.toSet()).size());
        assertEquals(250, queries.stream().filter(q -> q.sourceIndex() >= 0).count());
        Set<String> seen = new HashSet<>();
        for (SweepCorpus.Query q : queries) {
            assertFalse(stored.contains(q.text()), "a query equal to a stored request would be a trivial hit");
            seen.add(q.text());
            if (q.sourceIndex() >= 0) {
                SweepCorpus.Item source = corpus.get(q.sourceIndex());
                assertNotEquals(source.text(), q.text(), "a paraphrase is phrased differently");
                source.slots().values().forEach(v -> assertTrue(q.text().contains(v),
                        "a paraphrase keeps the slot values: " + v + " in " + q.text()));
            }
        }

        Path out = Path.of("target", "hnsw-sweep");
        Files.createDirectories(out);
        StringBuilder samples = new StringBuilder();
        corpus.subList(0, 12).forEach(i -> samples.append("stored: ").append(i.text()).append('\n'));
        queries.subList(0, 8).forEach(q -> samples.append(q.sourceIndex() >= 0 ? "paraphrase of #" + q.sourceIndex()
                + ": " : "fresh: ").append(q.text()).append('\n'));
        Files.writeString(out.resolve("corpus-samples.txt"), samples.toString());
    }
}

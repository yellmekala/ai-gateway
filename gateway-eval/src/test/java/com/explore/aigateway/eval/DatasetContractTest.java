// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.eval;

import com.explore.aigateway.core.eval.AssertionEvaluator;
import com.explore.aigateway.core.eval.AssertionResult;
import com.explore.aigateway.core.eval.EvalCase;
import com.explore.aigateway.core.eval.EvalDataset;
import com.explore.aigateway.core.eval.EvalScoring;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The CI job for {@code gateway-eval} (plan 6.5). No network, no model, no database: it checks the datasets
 * themselves, deterministically.
 * <ul>
 *   <li>every dataset file parses and obeys the same rules the API applies (assertion specs, unique keys,
 *       synthetic inputs);</li>
 *   <li>every case has a hand-written passing and failing example, and its assertion accepts the first and
 *       rejects the second, so no assertion is vacuous;</li>
 *   <li>a published dataset file never changes: edits are caught by a pinned checksum, and a change is a new
 *       version file.</li>
 * </ul>
 */
@DisplayName("Reference datasets (plan 6.1, 6.5)")
class DatasetContractTest {

    private static final Pattern FILE = Pattern.compile("(.+)/v(\\d+)\\.json");

    private record Ref(String promptId, int version) {
    }

    private static Path datasetsRoot() {
        try {
            return Paths.get(DatasetFiles.class.getResource("/datasets").toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<Ref> discover() throws IOException {
        Path root = datasetsRoot();
        List<Ref> refs = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root)) {
            files.filter(p -> p.toString().endsWith(".json") && !p.toString().endsWith(".fixtures.json")).forEach(p -> {
                Matcher m = FILE.matcher(root.relativize(p).toString().replace('\\', '/'));
                assertTrue(m.matches(), "dataset files are named <promptId>/v<n>.json: " + p);
                refs.add(new Ref(m.group(1), Integer.parseInt(m.group(2))));
            });
        }
        return refs;
    }

    @Test
    @DisplayName("there is at least one reference dataset, and every file loads under the API's own rules")
    void everyDatasetLoads() throws IOException {
        List<Ref> refs = discover();
        assertFalse(refs.isEmpty(), "no datasets found");
        for (Ref ref : refs) {
            EvalDataset dataset = DatasetFiles.load(ref.promptId(), ref.version());
            assertEquals(ref.version(), dataset.datasetVersion());
            assertFalse(dataset.cases().isEmpty(), ref.toString());
        }
    }

    @Test
    @DisplayName("every case has fixtures, and its assertion accepts the passing example and rejects the failing one")
    void assertionsDiscriminate() throws IOException {
        for (Ref ref : discover()) {
            EvalDataset dataset = DatasetFiles.load(ref.promptId(), ref.version());
            Map<String, DatasetFiles.Fixture> fixtures = DatasetFiles.fixtures(ref.promptId(), ref.version());
            assertEquals(dataset.cases().stream().map(EvalCase::caseKey).sorted().toList(),
                    fixtures.keySet().stream().sorted().toList(), "fixtures cover exactly the dataset's cases: " + ref);
            for (EvalCase c : dataset.cases()) {
                DatasetFiles.Fixture f = fixtures.get(c.caseKey());
                AssertionResult accepted = AssertionEvaluator.evaluate(c.assertion(), f.passes());
                AssertionResult rejected = AssertionEvaluator.evaluate(c.assertion(), f.fails());
                assertTrue(accepted.passed(), ref + " " + c.caseKey() + " rejects its own passing example");
                assertFalse(rejected.passed(), ref + " " + c.caseKey() + " accepts its own failing example");
            }
        }
    }

    @Test
    @DisplayName("scored end to end: all passing examples clear the threshold, all failing examples are refused with every case listed")
    void degradedAnswersAreRefused() throws IOException {
        for (Ref ref : discover()) {
            EvalDataset dataset = DatasetFiles.load(ref.promptId(), ref.version());
            Map<String, DatasetFiles.Fixture> fixtures = DatasetFiles.fixtures(ref.promptId(), ref.version());
            EvalScoring.Summary good = EvalScoring.score(outcomes(dataset, fixtures, true), new java.math.BigDecimal("90"));
            EvalScoring.Summary bad = EvalScoring.score(outcomes(dataset, fixtures, false), new java.math.BigDecimal("90"));
            assertTrue(good.promotionAllowed(), ref.toString());
            assertEquals(new java.math.BigDecimal("100.00"), good.scorePct());
            assertFalse(bad.promotionAllowed(), ref.toString());
            assertEquals(new java.math.BigDecimal("0.00"), bad.scorePct());
            assertEquals(dataset.cases().size(), bad.failing().size(), "every failing case is listed");
        }
    }

    private static List<EvalScoring.CaseOutcome> outcomes(EvalDataset dataset, Map<String, DatasetFiles.Fixture> fixtures,
                                                          boolean passing) {
        List<EvalScoring.CaseOutcome> out = new ArrayList<>();
        for (EvalCase c : dataset.cases()) {
            String answer = passing ? fixtures.get(c.caseKey()).passes() : fixtures.get(c.caseKey()).fails();
            AssertionResult r = AssertionEvaluator.evaluate(c.assertion(), answer);
            out.add(new EvalScoring.CaseOutcome(c.caseKey(), c.assertion().type(), c.weight(), r.passed(), r.reason()));
        }
        return out;
    }

    @Test
    @DisplayName("a published dataset file never changes: its checksum is pinned, and a change is a new version")
    void publishedDatasetsAreImmutable() throws Exception {
        Path pinFile = Paths.get(DatasetFiles.class.getResource("/datasets/CHECKSUMS.sha256").toURI());
        Map<String, String> pinned = new TreeMap<>();
        for (String line : Files.readAllLines(pinFile, StandardCharsets.UTF_8)) {
            if (!line.isBlank() && !line.startsWith("#")) {
                String[] parts = line.trim().split("\\s+", 2);
                pinned.put(parts[1], parts[0]);
            }
        }
        Map<String, String> actual = new TreeMap<>();
        Path root = datasetsRoot();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path p : (Iterable<Path>) files.filter(f -> f.toString().endsWith(".json"))::iterator) {
                actual.put(root.relativize(p).toString().replace('\\', '/'), sha256(p));
            }
        }
        assertEquals(pinned, actual, "A dataset file changed, or a new one has no pin. Datasets are immutable: "
                + "publish a new version file (v2) and add its checksum to CHECKSUMS.sha256 instead of editing v1.");
    }

    private static String sha256(Path file) throws Exception {
        // Line endings are normalised so the pin holds on any checkout.
        String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8).replace("\r\n", "\n");
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(digest);
    }

    @Test
    void fixturesAreNotAnApiBody() {
        // The cases file is the API body; the fixtures file is not, and is never sent to a model.
        assertNotNull(DatasetFiles.class.getResource("/datasets/recon.break-class/v1.json"));
        assertNotNull(DatasetFiles.class.getResource("/datasets/recon.break-class/v1.fixtures.json"));
    }
}

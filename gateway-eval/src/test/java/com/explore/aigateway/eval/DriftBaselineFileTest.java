// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.eval;

import com.explore.aigateway.core.eval.AssertionType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * D1.2.4: the frozen drift baseline is internally consistent. Its bytes are pinned in HARNESS_CHECKSUMS.sha256 (see
 * {@link HarnessFixtureChecksumTest}); this checks that the recorded result matches its own cases, so a hand edit of
 * the score or a case list cannot slip through a refresh.
 */
@DisplayName("Drift baseline file is consistent (D1.2.4)")
class DriftBaselineFileTest {

    private static final String FILE = "/baselines/drift.stub-smoke/v1.baseline.json";

    @Test
    void recordedResultMatchesTheCases() throws IOException {
        JsonNode root;
        try (InputStream in = getClass().getResourceAsStream(FILE)) {
            assertNotNull(in, FILE);
            root = new ObjectMapper().readTree(in);
        }
        assertTrue(root.get("promptChecksum").asText().matches("[0-9a-f]{64}"), "promptChecksum is a SHA-256");
        Set<String> keys = new HashSet<>();
        BigDecimal total = BigDecimal.ZERO;
        BigDecimal earned = BigDecimal.ZERO;
        JsonNode recorded = root.get("result").get("cases");
        for (JsonNode c : root.get("cases")) {
            String key = c.get("caseKey").asText();
            assertTrue(keys.add(key), "duplicate case " + key);
            AssertionType.valueOf(c.get("assertion").get("type").asText());
            assertTrue(recorded.has(key), "no recorded result for " + key);
            BigDecimal weight = c.hasNonNull("weight") ? new BigDecimal(c.get("weight").asText()) : BigDecimal.ONE;
            total = total.add(weight);
            if (recorded.get(key).asBoolean()) {
                earned = earned.add(weight);
            }
        }
        assertEquals(keys.size(), recorded.size(), "recorded results for cases that do not exist");
        BigDecimal score = earned.multiply(new BigDecimal("100")).divide(total, 2, RoundingMode.DOWN);
        assertEquals(score, new BigDecimal(root.get("result").get("scorePct").asText()), "scorePct is the cases' score");
        assertTrue(new BigDecimal(root.get("thresholds").get("maxScoreDropPct").asText()).signum() >= 0);
        assertTrue(root.get("thresholds").get("maxNewlyFailingCases").asInt() >= 0);
    }
}

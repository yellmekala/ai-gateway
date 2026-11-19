// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.eval;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("Drift against a frozen baseline (D1.2.4)")
class DriftCheckTest {

    private static Map<String, Boolean> cases(Object... pairs) {
        Map<String, Boolean> m = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            m.put((String) pairs[i], (Boolean) pairs[i + 1]);
        }
        return m;
    }

    private static EvalScoring.CaseOutcome outcome(String key, boolean passed) {
        return new EvalScoring.CaseOutcome(key, AssertionType.CONTAINS, BigDecimal.ONE, passed, passed ? "OK" : "X");
    }

    private static final DriftCheck.Baseline BASELINE = new DriftCheck.Baseline("smoke@v1", new BigDecimal("75.00"),
            cases("a", true, "b", true, "c", true, "d", false), new BigDecimal("5.00"), 0);

    @Test
    @DisplayName("the same results as the baseline are no drift; a known failure does not alert")
    void sameResultsAreQuiet() {
        DriftCheck.Report r = DriftCheck.compare(BASELINE,
                List.of(outcome("a", true), outcome("b", true), outcome("c", true), outcome("d", false)),
                new BigDecimal("75.00"));
        assertFalse(r.breached());
        assertEquals(0, r.scoreDeltaPct().signum());
        assertTrue(r.newlyFailing().isEmpty());
    }

    @Test
    @DisplayName("one case that passed in the baseline and now fails breaches a zero-tolerance baseline")
    void newlyFailingBreaches() {
        DriftCheck.Report r = DriftCheck.compare(BASELINE,
                List.of(outcome("a", true), outcome("b", false), outcome("c", true), outcome("d", false)),
                new BigDecimal("50.00"));
        assertTrue(r.breached());
        assertEquals(List.of("b"), r.newlyFailing());
        assertEquals(new BigDecimal("-25.00"), r.scoreDeltaPct());
    }

    @Test
    @DisplayName("a missing case counts as newly failing, so a shorter run cannot hide drift")
    void missingCaseIsAFailure() {
        DriftCheck.Report r = DriftCheck.compare(BASELINE,
                List.of(outcome("a", true), outcome("b", true), outcome("d", false)), new BigDecimal("75.00"));
        assertTrue(r.breached());
        assertEquals(List.of("c"), r.newlyFailing());
    }

    @Test
    @DisplayName("the score threshold is inclusive: a drop equal to the limit passes, a larger one breaches")
    void scoreThresholdInclusive() {
        DriftCheck.Baseline tolerant = new DriftCheck.Baseline("x", new BigDecimal("80.00"),
                cases("a", true, "b", false), new BigDecimal("5.00"), 5);
        assertFalse(DriftCheck.compare(tolerant, List.of(outcome("a", true), outcome("b", false)),
                new BigDecimal("75.00")).breached());
        assertTrue(DriftCheck.compare(tolerant, List.of(outcome("a", true), outcome("b", false)),
                new BigDecimal("74.99")).breached());
    }

    @Test
    @DisplayName("an improvement is reported as newly passing and never breaches")
    void improvementIsNotDrift() {
        DriftCheck.Report r = DriftCheck.compare(BASELINE,
                List.of(outcome("a", true), outcome("b", true), outcome("c", true), outcome("d", true)),
                new BigDecimal("100.00"));
        assertFalse(r.breached());
        assertEquals(List.of("d"), r.newlyPassing());
    }

    @Test
    @DisplayName("a baseline without cases or with a negative threshold is refused")
    void invalidBaseline() {
        assertThrows(IllegalArgumentException.class, () -> new DriftCheck.Baseline("x", BigDecimal.TEN, Map.of(),
                BigDecimal.ONE, 0));
        assertThrows(IllegalArgumentException.class, () -> new DriftCheck.Baseline("x", BigDecimal.TEN,
                cases("a", true), new BigDecimal("-1"), 0));
    }
}

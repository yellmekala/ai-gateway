// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.eval;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("Scoring, dataset rules and the nondeterminism policy (plan 6.2, 6.3)")
class EvalScoringTest {

    private static EvalScoring.CaseOutcome outcome(String key, String weight, boolean passed) {
        return new EvalScoring.CaseOutcome(key, AssertionType.EQUALS, new BigDecimal(weight), passed,
                passed ? "OK" : "NOT_EQUAL");
    }

    private static BigDecimal pct(String v) {
        return new BigDecimal(v);
    }

    @Test
    void weightedScoreAgainstThreshold() {
        var summary = EvalScoring.score(List.of(outcome("a", "1", true), outcome("b", "1", true),
                outcome("c", "2", false)), pct("90"));
        assertEquals(pct("50.00"), summary.scorePct());
        assertEquals(2, summary.passed());
        assertEquals(1, summary.failed());
        assertFalse(summary.promotionAllowed());
        assertEquals(List.of(new EvalScoring.FailingCase("c", "EQUALS", "NOT_EQUAL")), summary.failing());
    }

    @Test
    void allPassingMeetsTheThreshold() {
        var summary = EvalScoring.score(List.of(outcome("a", "1", true), outcome("b", "3", true)), pct("100"));
        assertEquals(pct("100.00"), summary.scorePct());
        assertTrue(summary.promotionAllowed());
        assertTrue(summary.failing().isEmpty());
    }

    @Test
    @DisplayName("the score is at or above the threshold, inclusive")
    void thresholdIsInclusive() {
        var summary = EvalScoring.score(List.of(outcome("a", "9", true), outcome("b", "1", false)), pct("90.00"));
        assertEquals(pct("90.00"), summary.scorePct());
        assertTrue(summary.promotionAllowed());
    }

    @Test
    @DisplayName("the score is truncated, never rounded up into a pass")
    void scoreDoesNotRoundUp() {
        // 2 of 3 equal weights is 66.666...: it must read 66.66, and 66.67 would clear a 66.67 threshold wrongly.
        var summary = EvalScoring.score(List.of(outcome("a", "1", true), outcome("b", "1", true),
                outcome("c", "1", false)), pct("66.67"));
        assertEquals(pct("66.66"), summary.scorePct());
        assertFalse(summary.promotionAllowed());
    }

    @Test
    void nothingToScoreAndBadThresholdsAreRefused() {
        assertThrows(EvalRuleViolation.class, () -> EvalScoring.score(List.of(), pct("90")));
        assertThrows(EvalRuleViolation.class, () -> EvalScoring.score(List.of(outcome("a", "1", true)), pct("0")));
        assertThrows(EvalRuleViolation.class, () -> EvalScoring.score(List.of(outcome("a", "1", true)), pct("100.01")));
        assertThrows(EvalRuleViolation.class, () -> EvalScoring.score(List.of(outcome("a", "1", true)), null));
    }

    // ---- datasets ----------------------------------------------------------------------------

    private static EvalCase kase(String key, String value) {
        return new EvalCase(key, Map.of("note", value),
                new AssertionSpec(AssertionType.EQUALS, "TIMING", null, true, null), null);
    }

    @Test
    void datasetRules() {
        assertThrows(EvalRuleViolation.class, () -> new EvalDataset("p", 1, List.of()));
        assertThrows(EvalRuleViolation.class, () -> new EvalDataset("p", 0, List.of(kase("a", "x"))));
        assertThrows(EvalRuleViolation.class, () -> new EvalDataset("p", 1, List.of(kase("a", "x"), kase("a", "y"))),
                "duplicate case keys");
        assertThrows(EvalRuleViolation.class, () -> new EvalCase("Bad Key", Map.of(),
                new AssertionSpec(AssertionType.EQUALS, "x", null, false, null), null));
        assertThrows(EvalRuleViolation.class, () -> new EvalCase("a", Map.of(),
                new AssertionSpec(AssertionType.EQUALS, "x", null, false, null), new BigDecimal("0")));
        List<EvalCase> tooMany = new java.util.ArrayList<>();
        for (int i = 0; i <= EvalDataset.MAX_CASES; i++) {
            tooMany.add(kase("c" + i, "x"));
        }
        assertThrows(EvalRuleViolation.class, () -> new EvalDataset("p", 1, tooMany));
    }

    @Test
    @DisplayName("a dataset holding a structured identifier is refused: fixtures must be synthetic")
    void syntheticOnly() {
        var e = assertThrows(EvalRuleViolation.class,
                () -> new EvalDataset("p", 1, List.of(kase("card", "refund 4111 1111 1111 1111 please"))));
        assertEquals(EvalRuleViolation.Rule.DATASET_NOT_SYNTHETIC, e.rule());
        assertFalse(e.getMessage().contains("4111"), "the refusal does not repeat the value");
        assertThrows(EvalRuleViolation.class,
                () -> new EvalDataset("p", 1, List.of(kase("mail", "write to jane.doe@example.com"))));
    }

    // ---- nondeterminism policy ---------------------------------------------------------------

    private static com.explore.aigateway.core.invocation.GenerationSettings temp(String t) {
        return new com.explore.aigateway.core.invocation.GenerationSettings(t == null ? null : new BigDecimal(t),
                null, 50, List.of(), null);
    }

    @Test
    void pinnedTemperatureRunsOnce() {
        assertEquals(1, EvalPolicy.repeatsFor(temp("0"), null));
        assertEquals(1, EvalPolicy.repeatsFor(temp("0.0"), 1));
        assertEquals(2, EvalPolicy.repeatsFor(temp("0"), 2));
    }

    @Test
    @DisplayName("settings that are not pinned to zero need at least three repeats, and may not ask for fewer")
    void unpinnedNeedsRepeats() {
        assertEquals(3, EvalPolicy.repeatsFor(temp("0.7"), null));
        assertEquals(3, EvalPolicy.repeatsFor(temp(null), null));
        assertThrows(EvalRuleViolation.class, () -> EvalPolicy.repeatsFor(temp("0.7"), 1));
        assertThrows(EvalRuleViolation.class, () -> EvalPolicy.repeatsFor(temp(null), 2));
    }

    @Test
    void repeatsAreCapped() {
        assertThrows(EvalRuleViolation.class, () -> EvalPolicy.repeatsFor(temp("0"), EvalPolicy.MAX_REPEATS + 1));
    }

    @Test
    void theRunRecordsItsPinnedSettings() {
        Map<String, Object> pinned = EvalPolicy.pinned(temp("0"), 1);
        assertEquals("0", pinned.get("temperature"));
        assertEquals(true, pinned.get("temperaturePinnedToZero"));
        assertEquals("ALL_REPEATS_MUST_PASS", pinned.get("passMode"));
        assertEquals(1, pinned.get("repeats"));
    }
}

// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.eval.judge;

import com.explore.aigateway.core.eval.judge.JudgePort;
import com.explore.aigateway.core.eval.judge.JudgeVerdict;
import com.explore.aigateway.core.eval.judge.Rubric;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 14.1: calibration against the hand-scored sample, with scripted judges. The live run is a separate, opt-in
 * test that needs a running gateway and a token in the environment; it is skipped otherwise.
 */
@DisplayName("Judge calibration against hand scores (14.1)")
class JudgeCalibrationTest {

    static final String SAMPLE = "/judge-calibration/recon-answers/v1.json";
    private static final Rubric R = Rubric.ANSWER_QUALITY_V1;

    /** A scripted judge that returns the hand scores of the item whose answer it is shown, shifted by {@code delta}. */
    private static JudgePort scripted(JudgeCalibration.Sample sample, int delta) {
        Map<String, Map<String, Integer>> byAnswer = new HashMap<>();
        sample.items().forEach(i -> byAnswer.put(i.answer(), i.human()));
        return (rubric, input, answer, key) -> {
            Map<String, Integer> shifted = new HashMap<>();
            byAnswer.get(answer).forEach((k, v) -> shifted.put(k, Math.max(1, Math.min(5, v + delta))));
            return new JudgePort.Judged(new JudgeVerdict.Scored(shifted), new BigDecimal("0.00000100"));
        };
    }

    @Test
    void theSampleCoversTheScale() {
        JudgeCalibration.Sample s = JudgeCalibration.Sample.load(SAMPLE);
        assertEquals(8, s.items().size());
        assertTrue(s.items().stream().anyMatch(i -> i.human().containsValue(1)), "a poor answer is in the sample");
        assertTrue(s.items().stream().anyMatch(i -> i.human().values().stream().allMatch(v -> v == 5)));
    }

    @Test
    void aJudgeThatAgreesScoresFullAgreementAndItsCostIsSummed() {
        JudgeCalibration.Sample s = JudgeCalibration.Sample.load(SAMPLE);
        JudgeCalibration.Report r = JudgeCalibration.run(s, R, scripted(s, 0), "calib-");
        assertEquals(8, r.scored());
        r.criteria().forEach(c -> {
            assertEquals(0, BigDecimal.ONE.compareTo(c.exact()), c.criterion());
            assertEquals(0, BigDecimal.ZERO.compareTo(c.meanAbsoluteError()), c.criterion());
        });
        assertEquals(0, new BigDecimal("0.00000800").compareTo(r.judgeCostUsd()));
    }

    @Test
    void aGenerousJudgeIsCaught() {
        JudgeCalibration.Sample s = JudgeCalibration.Sample.load(SAMPLE);
        JudgeCalibration.Report r = JudgeCalibration.run(s, R, scripted(s, +1), "calib-");
        JudgeCalibration.CriterionAgreement faithfulness = r.criteria().stream()
                .filter(c -> c.criterion().equals("faithfulness")).findFirst().orElseThrow();
        assertTrue(faithfulness.exact().compareTo(new BigDecimal("0.5")) < 0);
        assertEquals(0, BigDecimal.ONE.compareTo(faithfulness.withinOne()));
    }

    @Test
    void aJudgeThatNeverAnswersHasNoCoverageAndNoAgreement() {
        JudgeCalibration.Sample s = JudgeCalibration.Sample.load(SAMPLE);
        JudgeCalibration.Report r = JudgeCalibration.run(s, R,
                (rubric, input, answer, key) -> new JudgePort.Judged(
                        new JudgeVerdict.NotScored(JudgeVerdict.UNPARSEABLE), BigDecimal.ZERO), "calib-");
        assertEquals(0, BigDecimal.ZERO.compareTo(r.coverage()));
        assertNull(r.criteria().get(0).exact());
        assertEquals(8, r.notScored().size());
    }

    @Test
    void aSampleScoredOnAnotherRubricIsRefused() {
        JudgeCalibration.Sample s = JudgeCalibration.Sample.load(SAMPLE);
        Rubric other = new Rubric("answer-quality", 2, R.criteria());
        assertThrows(IllegalArgumentException.class, () -> JudgeCalibration.run(s, other, scripted(s, 0), "k-"));
    }

    /**
     * The real calibration: the judge is whatever model the running gateway routes to (a paid call on a real
     * provider, 8 calls at temperature 0 with at most 64 output tokens). Runs only with GATEWAY_URL and
     * GATEWAY_TOKEN set, and only on explicit go-ahead. Each call's cost is on its ledger row, idempotency key
     * {@code calib-<run>-<caseKey>}.
     */
    @Test
    @EnabledIfEnvironmentVariable(named = "GATEWAY_URL", matches = "https?://.+")
    @EnabledIfEnvironmentVariable(named = "GATEWAY_TOKEN", matches = ".+")
    void liveCalibrationThroughTheGateway() throws IOException {
        JudgeCalibration.Sample s = JudgeCalibration.Sample.load(SAMPLE);
        // A fresh run id every time: re-using a run's keys would be replayed (IDEMPOTENT_REPLAY), and a replay
        // carries no output because the gateway never stores text, so it could not be scored.
        String prefix = "calib-" + UUID.randomUUID().toString().substring(0, 8) + "-";
        JudgeCalibration.Report r = JudgeCalibration.run(s, R,
                new GatewayChatJudge(System.getenv("GATEWAY_URL"), System.getenv("GATEWAY_TOKEN")), prefix);
        String text = "# 14.1 live judge calibration. Ledger rows: idempotency_key LIKE '" + prefix + "%'\n" + r.render();
        Path out = Path.of("target", "judge-calibration.txt");
        Files.createDirectories(out.getParent());
        Files.writeString(out, text);
    }
}

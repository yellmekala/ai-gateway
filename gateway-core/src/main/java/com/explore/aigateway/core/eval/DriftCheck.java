// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.eval;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Compares a fresh evaluation of a frozen baseline with the result recorded when the baseline was frozen (D1.2.4).
 * Pure: the caller runs the cases and passes the outcomes in.
 * <p>
 * Drift is <em>regression against the baseline</em>, not a low score: a case that already failed when the baseline
 * was frozen is known and does not alert again. Two thresholds, both inclusive limits:
 * <ul>
 *   <li>{@code maxScoreDropPct}: how many percentage points the weighted score may fall below the baseline score;</li>
 *   <li>{@code maxNewlyFailingCases}: how many cases that passed in the baseline may now fail.</li>
 * </ul>
 * A case in the baseline that the run did not produce counts as newly failing, so a shrinking run cannot hide drift.
 */
public final class DriftCheck {

    /** What was recorded when the baseline was frozen. */
    public record Baseline(String baselineId, BigDecimal scorePct, Map<String, Boolean> casePassed,
                           BigDecimal maxScoreDropPct, int maxNewlyFailingCases) {

        public Baseline {
            Objects.requireNonNull(baselineId, "baselineId");
            Objects.requireNonNull(scorePct, "scorePct");
            Objects.requireNonNull(maxScoreDropPct, "maxScoreDropPct");
            if (casePassed == null || casePassed.isEmpty()) {
                throw new IllegalArgumentException("a baseline needs at least one case");
            }
            if (maxScoreDropPct.signum() < 0 || maxNewlyFailingCases < 0) {
                throw new IllegalArgumentException("thresholds are not negative");
            }
            casePassed = Map.copyOf(new LinkedHashMap<>(casePassed));
        }
    }

    public record Report(String baselineId, BigDecimal baselineScorePct, BigDecimal currentScorePct,
                         BigDecimal scoreDeltaPct, List<String> newlyFailing, List<String> newlyPassing,
                         boolean breached) {
    }

    private DriftCheck() {
    }

    public static Report compare(Baseline baseline, List<EvalScoring.CaseOutcome> current, BigDecimal currentScorePct) {
        Map<String, Boolean> now = new LinkedHashMap<>();
        current.forEach(o -> now.put(o.caseKey(), o.passed()));
        List<String> newlyFailing = new ArrayList<>();
        List<String> newlyPassing = new ArrayList<>();
        baseline.casePassed().keySet().stream().sorted().forEach(key -> {
            boolean before = baseline.casePassed().get(key);
            Boolean after = now.get(key);
            if (before && (after == null || !after)) {
                newlyFailing.add(key);
            } else if (!before && Boolean.TRUE.equals(after)) {
                newlyPassing.add(key);
            }
        });
        BigDecimal delta = currentScorePct.subtract(baseline.scorePct());
        boolean breached = delta.negate().compareTo(baseline.maxScoreDropPct()) > 0
                || newlyFailing.size() > baseline.maxNewlyFailingCases();
        return new Report(baseline.baselineId(), baseline.scorePct(), currentScorePct, delta,
                List.copyOf(newlyFailing), List.copyOf(newlyPassing), breached);
    }
}

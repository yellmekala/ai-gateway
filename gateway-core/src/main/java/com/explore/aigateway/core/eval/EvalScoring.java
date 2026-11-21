// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.eval;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * Weighted pass rate against a threshold.
 * <p>
 * {@code score = sum(weight of passed cases) / sum(weight of all cases) * 100}, truncated (not rounded)
 * to two places: a score of 89.996 must not round up into a pass at a threshold of 90.00. Promotion is
 * allowed when the score is at or above the threshold. A dataset with no cases never passes.
 */
public final class EvalScoring {

    /** What happened to one case after its repeats: it passed only if every repeat did. */
    public record CaseOutcome(String caseKey, AssertionType assertionType, BigDecimal weight, boolean passed,
                              String reason) {
    }

    /** One entry of a run's failing-case list. Codes only, never output text. */
    public record FailingCase(String caseKey, String assertionType, String reason) {
    }

    public record Summary(int passed, int failed, BigDecimal scorePct, BigDecimal thresholdPct,
                          boolean promotionAllowed, List<FailingCase> failing) {
    }

    private EvalScoring() {
    }

    public static Summary score(List<CaseOutcome> outcomes, BigDecimal thresholdPct) {
        if (outcomes.isEmpty()) {
            throw new EvalRuleViolation(EvalRuleViolation.Rule.INVALID_DATASET, "Nothing to score.");
        }
        if (thresholdPct == null || thresholdPct.signum() <= 0 || thresholdPct.compareTo(new BigDecimal("100")) > 0) {
            throw new EvalRuleViolation(EvalRuleViolation.Rule.INVALID_POLICY,
                    "The threshold is a percentage above 0 and at most 100.");
        }
        BigDecimal total = BigDecimal.ZERO;
        BigDecimal earned = BigDecimal.ZERO;
        int passed = 0;
        List<FailingCase> failing = new java.util.ArrayList<>();
        for (CaseOutcome o : outcomes) {
            total = total.add(o.weight());
            if (o.passed()) {
                earned = earned.add(o.weight());
                passed++;
            } else {
                failing.add(new FailingCase(o.caseKey(), o.assertionType().name(), o.reason()));
            }
        }
        BigDecimal score = earned.multiply(new BigDecimal("100")).divide(total, 2, RoundingMode.DOWN);
        BigDecimal threshold = thresholdPct.setScale(2, RoundingMode.HALF_UP);
        return new Summary(passed, outcomes.size() - passed, score, threshold,
                score.compareTo(threshold) >= 0, List.copyOf(failing));
    }
}

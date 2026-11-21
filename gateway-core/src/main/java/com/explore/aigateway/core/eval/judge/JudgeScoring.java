// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.eval.judge;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * Turns verdicts into one advisory percentage. Per case: the weighted mean of {@code (score - 1) / 4}, so 1 maps
 * to 0 and 5 to 100. Over the run: the plain mean of the scored cases, truncated to two places like the
 * deterministic score. Unscored cases are counted, not averaged in as zero: a judge that failed to answer has
 * said nothing about the candidate. No scored case means no score (null), never 0.
 */
public final class JudgeScoring {

    private static final BigDecimal HUNDRED = new BigDecimal("100");
    private static final BigDecimal RANGE = BigDecimal.valueOf(Rubric.MAX_SCORE - Rubric.MIN_SCORE);

    public record CaseJudgement(String caseKey, JudgeVerdict verdict) {
    }

    public record Summary(int judged, int notScored, BigDecimal advisoryScorePct) {
    }

    private JudgeScoring() {
    }

    public static BigDecimal casePct(Rubric rubric, JudgeVerdict.Scored scored) {
        BigDecimal total = BigDecimal.ZERO;
        BigDecimal weights = BigDecimal.ZERO;
        for (Rubric.Criterion c : rubric.criteria()) {
            BigDecimal normalised = BigDecimal.valueOf(scored.scores().get(c.key()) - Rubric.MIN_SCORE)
                    .divide(RANGE, 10, RoundingMode.DOWN);
            total = total.add(normalised.multiply(c.weight()));
            weights = weights.add(c.weight());
        }
        return total.multiply(HUNDRED).divide(weights, 10, RoundingMode.DOWN);
    }

    public static Summary score(Rubric rubric, List<CaseJudgement> judgements) {
        int judged = 0;
        BigDecimal sum = BigDecimal.ZERO;
        for (CaseJudgement j : judgements) {
            if (j.verdict() instanceof JudgeVerdict.Scored s) {
                judged++;
                sum = sum.add(casePct(rubric, s));
            }
        }
        BigDecimal pct = judged == 0 ? null : sum.divide(BigDecimal.valueOf(judged), 2, RoundingMode.DOWN);
        return new Summary(judged, judgements.size() - judged, pct);
    }
}

// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.eval.judge;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The model-graded score of one evaluation run, stored next to it and apart from it (ADR-22).
 * <p>
 * <b>Advisory only.</b> Promotion reads {@code eval_run} and nothing else; there is no path from this record to
 * a promotion decision, and {@code PromotionIgnoresJudgeIT} and {@code JudgeIsolationTest} keep it that way.
 * Holds integer scores and reason codes, never the judge's text or the candidate's output.
 * {@code judgeCostUsd} is the sum of the judge calls' ledger costs; each call also has its own ledger row.
 */
public record JudgeRun(UUID id,
                       String tenantId,
                       UUID evalRunId,
                       String rubricId,
                       int rubricVersion,
                       int judged,
                       int notScored,
                       BigDecimal advisoryScorePct,
                       BigDecimal judgeCostUsd,
                       List<JudgeScoring.CaseJudgement> cases,
                       String ranBy,
                       Instant ranAt) {

    public JudgeRun {
        cases = cases == null ? List.of() : List.copyOf(cases);
    }

    /** Always true. A method rather than a comment, so every view of the record says it. */
    public boolean advisory() {
        return true;
    }
}

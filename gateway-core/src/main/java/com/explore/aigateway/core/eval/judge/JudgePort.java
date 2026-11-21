// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.eval.judge;

import java.math.BigDecimal;
import java.util.Map;

/**
 * Asks a model to grade one answer. The gateway's implementation sends the call through the normal invocation
 * path as the evaluating tenant, so every judge call is masked, budget-checked, rate-limited and written to the
 * ledger with its cost like any other call. Tests use the stub provider as a scripted judge.
 * <p>
 * An implementation never throws for a failed call: it returns {@link JudgeVerdict.NotScored} with
 * {@link JudgeVerdict#CALL_FAILED}. A judge outage leaves the deterministic result untouched.
 */
public interface JudgePort {

    /** The verdict and the call's cost from its ledger row (zero when nothing was charged). */
    record Judged(JudgeVerdict verdict, BigDecimal costUsd) {
    }

    /** {@code callKey} is unique per case and run; it becomes the call's idempotency key. */
    Judged judge(Rubric rubric, Map<String, String> caseInput, String candidateOutput, String callKey);
}

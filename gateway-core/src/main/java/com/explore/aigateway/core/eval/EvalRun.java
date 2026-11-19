// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.eval;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The stored result of evaluating one prompt version against one dataset: promotion evidence.
 * <p>
 * {@code candidateChecksum} binds the run to exact content. Promotion compares it with the checksum of
 * the version being promoted, so a run cannot clear a different artifact than the one it measured.
 * Failing cases carry codes only.
 */
public record EvalRun(UUID id,
                      String tenantId,
                      String promptId,
                      int candidateVersion,
                      String candidateChecksum,
                      int datasetVersion,
                      Map<String, Object> pinnedSettings,
                      int passed,
                      int failed,
                      BigDecimal scorePct,
                      BigDecimal thresholdPct,
                      boolean promotionAllowed,
                      List<EvalScoring.FailingCase> failingCases,
                      String ranBy,
                      Instant ranAt) {

    public EvalRun {
        pinnedSettings = pinnedSettings == null ? Map.of() : pinnedSettings;
        failingCases = failingCases == null ? List.of() : List.copyOf(failingCases);
    }
}

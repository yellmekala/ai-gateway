// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.eval.judge;

import java.util.Map;

/**
 * What the judge said about one case: integer scores per criterion, or a reason code. Never the judge's text,
 * which may quote the candidate's output and is therefore payload.
 */
public sealed interface JudgeVerdict {

    String UNPARSEABLE = "JUDGE_UNPARSEABLE";
    String MISSING_CRITERION = "JUDGE_MISSING_CRITERION";
    String OUT_OF_RANGE = "JUDGE_SCORE_OUT_OF_RANGE";
    String CALL_FAILED = "JUDGE_CALL_FAILED";
    String NO_OUTPUT = "JUDGE_NO_OUTPUT";

    record Scored(Map<String, Integer> scores) implements JudgeVerdict {
        public Scored {
            scores = Map.copyOf(scores);
        }
    }

    /** {@code reason} is one of the codes above. */
    record NotScored(String reason) implements JudgeVerdict {
    }
}

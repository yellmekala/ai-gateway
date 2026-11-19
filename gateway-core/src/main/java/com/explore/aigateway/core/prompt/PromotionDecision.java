// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.prompt;

import com.explore.aigateway.core.eval.EvalScoring;

import java.util.List;
import java.util.UUID;

/** Outcome of checking one promotion request against the locked current state. */
public sealed interface PromotionDecision {

    enum Kind {
        /** A version that has never been active becomes active. */
        PROMOTED,
        /** A version that was active before becomes active again. */
        ROLLED_BACK
    }

    enum Refusal {
        /** The caller's checksum is not the checksum of the version being promoted. */
        CHECKSUM_MISMATCH,
        /** The active version is not the one the caller expected; someone else promoted first. */
        ACTIVE_VERSION_CHANGED,
        ALREADY_ACTIVE,
        /** The version has never been active and the request named no evaluation run. */
        EVAL_REQUIRED,
        /** The named run does not exist for this tenant. */
        EVAL_RUN_NOT_FOUND,
        /** The run evaluated a different prompt or a different version. */
        EVAL_RUN_FOR_OTHER_VERSION,
        /** The run measured different content than the version being promoted. */
        EVAL_CHECKSUM_MISMATCH,
        /** The run scored below the threshold. */
        EVAL_NOT_PERMITTED
    }

    /**
     * {@code fromVersion} is null when nothing was active before. {@code evalRunId} is the evidence that
     * cleared the promotion, or null for a rollback to a version that was already active once.
     */
    record Allowed(Integer fromVersion, Kind kind, UUID evalRunId) implements PromotionDecision {

        public Allowed(Integer fromVersion, Kind kind) {
            this(fromVersion, kind, null);
        }
    }

    /** {@code failingCases} is filled for {@link Refusal#EVAL_NOT_PERMITTED}: codes, never output text. */
    record Refused(Refusal reason, Integer activeVersion, List<EvalScoring.FailingCase> failingCases)
            implements PromotionDecision {

        public Refused {
            failingCases = failingCases == null ? List.of() : List.copyOf(failingCases);
        }

        public Refused(Refusal reason, Integer activeVersion) {
            this(reason, activeVersion, List.of());
        }
    }
}

// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.prompt;

import com.explore.aigateway.core.eval.EvalRun;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Decides whether a promotion may proceed. Called inside the promotion transaction, after the
 * prompt's rows are locked, so the state it sees cannot change before the decision is applied.
 * <p>
 * Checks, in order:
 * <ol>
 *   <li><b>Checksum.</b> The caller names the checksum of the content they reviewed. If it is not
 *       the checksum of the version being promoted, they reviewed something else. This is the
 *       anti-drift control, and it comes first because it is the one that matters most.</li>
 *   <li><b>Already active.</b> Promoting the active version is a no-op the caller should hear about.</li>
 *   <li><b>Evaluation gate</b> (Phase 6). A version that has never been active needs an evaluation run
 *       that (a) exists for this tenant, (b) is about this prompt and this version, (c) measured
 *       exactly this content (same checksum) and (d) scored at or above the threshold. The run is read
 *       inside the same transaction, after the row lock. <b>Rolling back</b> to a version that was
 *       active before skips the gate: it was cleared when it first went live, and an emergency
 *       rollback must not be blocked by a dataset or a provider outage.</li>
 *   <li><b>Expected active version.</b> A compare-and-set on the active pointer. Two owners promoting
 *       different versions at once both expect the same current version; the row lock makes them
 *       take turns, and the second sees that the pointer moved and is refused instead of silently
 *       overwriting the first.</li>
 * </ol>
 * There is deliberately no overload without the evidence arguments: a caller that forgot them would
 * skip the gate.
 */
public final class PromotionPolicy {

    private PromotionPolicy() {
    }

    public static PromotionDecision decide(PromptVersion target,
                                           Optional<PromptVersion> currentActive,
                                           String candidateChecksum,
                                           Integer expectedActiveVersion,
                                           UUID evalRunId,
                                           Optional<EvalRun> evidence) {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(evidence, "evidence");
        Integer activeVersion = currentActive.map(PromptVersion::version).orElse(null);

        if (candidateChecksum == null || !candidateChecksum.equals(target.checksum())) {
            return new PromotionDecision.Refused(PromotionDecision.Refusal.CHECKSUM_MISMATCH, activeVersion);
        }
        if (target.status() == PromptStatus.ACTIVE) {
            return new PromotionDecision.Refused(PromotionDecision.Refusal.ALREADY_ACTIVE, activeVersion);
        }
        boolean rollback = target.status() == PromptStatus.ROLLED_BACK;
        UUID clearedBy = null;
        if (!rollback) {
            if (evalRunId == null) {
                return new PromotionDecision.Refused(PromotionDecision.Refusal.EVAL_REQUIRED, activeVersion);
            }
            if (evidence.isEmpty()) {
                return new PromotionDecision.Refused(PromotionDecision.Refusal.EVAL_RUN_NOT_FOUND, activeVersion);
            }
            EvalRun run = evidence.get();
            if (!run.promptId().equals(target.promptId()) || run.candidateVersion() != target.version()) {
                return new PromotionDecision.Refused(PromotionDecision.Refusal.EVAL_RUN_FOR_OTHER_VERSION,
                        activeVersion);
            }
            if (!run.candidateChecksum().equals(target.checksum())) {
                return new PromotionDecision.Refused(PromotionDecision.Refusal.EVAL_CHECKSUM_MISMATCH, activeVersion);
            }
            if (!run.promotionAllowed()) {
                return new PromotionDecision.Refused(PromotionDecision.Refusal.EVAL_NOT_PERMITTED, activeVersion,
                        run.failingCases());
            }
            clearedBy = run.id();
        }
        if (!Objects.equals(activeVersion, expectedActiveVersion)) {
            return new PromotionDecision.Refused(PromotionDecision.Refusal.ACTIVE_VERSION_CHANGED, activeVersion);
        }
        PromotionDecision.Kind kind = rollback ? PromotionDecision.Kind.ROLLED_BACK : PromotionDecision.Kind.PROMOTED;
        return new PromotionDecision.Allowed(activeVersion, kind, clearedBy);
    }
}

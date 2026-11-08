package com.explore.aigateway.core.prompt;

import java.util.Objects;
import java.util.Optional;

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
 *   <li><b>Expected active version.</b> A compare-and-set on the active pointer. Two owners promoting
 *       different versions at once both expect the same current version; the row lock makes them
 *       take turns, and the second sees that the pointer moved and is refused instead of silently
 *       overwriting the first.</li>
 * </ol>
 * Phase 6 adds the evaluation gate between steps 1 and 2: the referenced eval run must have
 * permitted promotion and must carry the same candidate checksum. Until then nothing here claims a
 * version was evaluated.
 */
public final class PromotionPolicy {

    private PromotionPolicy() {
    }

    public static PromotionDecision decide(PromptVersion target,
                                           Optional<PromptVersion> currentActive,
                                           String candidateChecksum,
                                           Integer expectedActiveVersion) {
        Objects.requireNonNull(target, "target");
        Integer activeVersion = currentActive.map(PromptVersion::version).orElse(null);

        if (candidateChecksum == null || !candidateChecksum.equals(target.checksum())) {
            return new PromotionDecision.Refused(PromotionDecision.Refusal.CHECKSUM_MISMATCH, activeVersion);
        }
        if (target.status() == PromptStatus.ACTIVE) {
            return new PromotionDecision.Refused(PromotionDecision.Refusal.ALREADY_ACTIVE, activeVersion);
        }
        if (!Objects.equals(activeVersion, expectedActiveVersion)) {
            return new PromotionDecision.Refused(PromotionDecision.Refusal.ACTIVE_VERSION_CHANGED, activeVersion);
        }
        PromotionDecision.Kind kind = target.status() == PromptStatus.ROLLED_BACK
                ? PromotionDecision.Kind.ROLLED_BACK
                : PromotionDecision.Kind.PROMOTED;
        return new PromotionDecision.Allowed(activeVersion, kind);
    }
}

package com.explore.aigateway.core.prompt;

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
        ALREADY_ACTIVE
    }

    /** {@code fromVersion} is null when nothing was active before. */
    record Allowed(Integer fromVersion, Kind kind) implements PromotionDecision {
    }

    record Refused(Refusal reason, Integer activeVersion) implements PromotionDecision {
    }
}

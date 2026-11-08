package com.explore.aigateway.core.prompt;

/**
 * Lifecycle of one prompt version. Content never changes; only this does, and only inside the
 * promotion transaction.
 * <p>
 * {@code CANDIDATE} is reserved for Phase 6, when a version that has passed evaluation is marked
 * ready. Until then a version goes straight from {@code DRAFT} to {@code ACTIVE}.
 */
public enum PromptStatus {
    DRAFT,
    CANDIDATE,
    ACTIVE,
    ROLLED_BACK
}

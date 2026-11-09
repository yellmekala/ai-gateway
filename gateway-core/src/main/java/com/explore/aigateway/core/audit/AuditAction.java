package com.explore.aigateway.core.audit;

/** Every action that leaves an audit record. Details carry ids and numbers, never payload text. */
public enum AuditAction {
    PROMPT_REGISTERED,
    PROMPT_PROMOTED,
    PROMPT_ROLLED_BACK,
    PROMPT_PROMOTION_REFUSED,
    /** An operator changed a tenant's budget limit (Phase 4). */
    BUDGET_LIMIT_CHANGED,
    /** The reconciler released a reservation whose projection never landed: the call never ran. */
    BUDGET_RESERVATION_RELEASED,
    /** A projected reservation outlived its expiry with no settlement: the process likely died mid-call. */
    BUDGET_RESERVATION_STRANDED,
    /** An unknown outcome passed its policy window and was settled at its estimate. */
    BUDGET_UNKNOWN_SETTLED_AT_ESTIMATE,
    /** An idempotency claim stuck in progress was marked unknown rather than released. */
    IDEMPOTENCY_CLAIM_STRANDED,
    /** An operator purged a tenant's cached responses. */
    CACHE_PURGED
}

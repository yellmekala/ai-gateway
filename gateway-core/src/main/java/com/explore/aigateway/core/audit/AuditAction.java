package com.explore.aigateway.core.audit;

public enum AuditAction {
    PROMPT_REGISTERED,
    PROMPT_PROMOTED,
    PROMPT_ROLLED_BACK,
    /** A refusal is recorded as deliberately as a success; an audit trail of successes only is incomplete. */
    PROMPT_PROMOTION_REFUSED
}

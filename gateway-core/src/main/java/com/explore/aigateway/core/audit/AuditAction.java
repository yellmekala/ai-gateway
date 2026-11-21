// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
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
    CACHE_PURGED,
    /** A dataset version was registered for a prompt (Phase 6). Ids and counts only. */
    EVAL_DATASET_REGISTERED,
    /** An evaluation run finished and was stored as promotion evidence (Phase 6). Ids, scores and counts only. */
    EVAL_RUN_RECORDED,
    EVAL_JUDGE_RECORDED,
    /** An operator put a poisoned outbox row back in line for the relay (Phase 8). Ids and the last error code. */
    OUTBOX_EVENT_REQUEUED,
    /** An operator exported a tenant's ledger metadata to object storage (Phase 11.12). Window, row count, key. */
    LEDGER_EXPORTED,
    /** An operator deleted a tenant's ledger exports from object storage (Phase 11.12). Object count only. */
    LEDGER_EXPORT_PURGED,
    /** A reviewer decided a review-queue item (D1.2.4). Ledger id, decision, label and reasons only. */
    REVIEW_DECIDED
}

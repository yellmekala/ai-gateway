// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.invocation;

/**
 * Every way an invocation can end. Each one writes exactly one ledger row.
 * <p>
 * Adding a value here is not a local change. It needs a row in {@code docs/FLOWS.md} section 10 and
 * a case in {@code LedgerCompletenessTest}; the build fails until both exist. That friction is the
 * point: a status nobody documented is a status nobody reconciles.
 */
public enum InvocationStatus {
    OK,
    FALLBACK_OK,
    CACHE_HIT_EXACT,
    CACHE_HIT_SEMANTIC,
    IDEMPOTENT_REPLAY,
    BUDGET_BLOCKED,
    RISK_BLOCKED,
    /** 13.2: no model cleared for the request's sensitivity level could take it. Never sent to an uncleared one. */
    SENSITIVITY_BLOCKED,
    NOT_SENT,
    RETRYABLE_FAILURE,
    PROVIDER_CONTRACT_FAILURE,
    UNKNOWN_OUTCOME,
    PARTIAL_STREAM,
    CACHE_DEGRADED,
    GOVERNANCE_UNAVAILABLE
}

// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.cache;

/** Where an answer came from, as recorded in the ledger's {@code cache_tier} column. */
public enum CacheTier {
    /** In-process Caffeine. */
    L1,
    /** Redis, encrypted. */
    L2,
    /** pgvector similarity match, encrypted. */
    SEMANTIC,
    /** The cache failed and the call went on without it (ADR-3: cache fails open). */
    DEGRADED
}

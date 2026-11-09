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

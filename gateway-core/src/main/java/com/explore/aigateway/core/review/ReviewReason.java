package com.explore.aigateway.core.review;

/** Why a call went to the review queue. */
public enum ReviewReason {
    /** The injection screen let the call through but flagged it (risk action ANNOTATE). */
    RISK_ANNOTATED,
    /** The injection screen refused the call (risk action BLOCK). */
    RISK_BLOCKED,
    /** The detectors classified the request RESTRICTED (card, IBAN, national id and similar). */
    RESTRICTED_DATA
}

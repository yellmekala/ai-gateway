// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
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

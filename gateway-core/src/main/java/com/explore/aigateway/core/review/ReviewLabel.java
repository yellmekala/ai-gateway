// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.review;

/**
 * The reviewer's label. A closed list on purpose: a free-text note could carry the very data the queue keeps out.
 * The labels feed screening calibration (false positives) and follow-up (true findings).
 */
public enum ReviewLabel {
    /** Nothing wrong; the screen was right to let it through or the flag was harmless. */
    BENIGN,
    /** The screen flagged or blocked something that was not an attack or not sensitive. */
    FALSE_POSITIVE,
    /** A real prompt-injection attempt. */
    PROMPT_INJECTION,
    /** Real sensitive data was sent. */
    SENSITIVE_DATA,
    /** Allowed by the screens but against tenant policy. */
    POLICY_VIOLATION
}

// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.budget;

/** What a limit does when it is reached. */
public enum Enforcement {
    /** Refuse the call with {@code BUDGET_BLOCKED}. */
    HARD_STOP,
    /** Let the call through and record that the limit was passed. */
    ALERT_ONLY
}

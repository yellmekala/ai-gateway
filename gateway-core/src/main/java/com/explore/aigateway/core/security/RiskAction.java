// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.security;

/** What the gateway does with a screened request. ANNOTATE lets it through and says so. */
public enum RiskAction {
    ALLOW,
    ANNOTATE,
    BLOCK
}

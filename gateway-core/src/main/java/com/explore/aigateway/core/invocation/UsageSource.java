// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.invocation;

/**
 * Where a token count came from.
 * <p>
 * A count computed before the call is an estimate in a specific tokeniser's encoding. A count the
 * provider returns is what it will bill. Both end up on ledger rows, so the row has to say which one
 * it is carrying, or a later reader will treat a guess as a fact.
 */
public enum UsageSource {
    PROVIDER_REPORTED,
    ESTIMATED
}

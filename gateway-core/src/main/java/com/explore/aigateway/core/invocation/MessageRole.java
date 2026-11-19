// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.invocation;

/**
 * Who a turn is from. {@link #TOOL} (D1.3.1, ADR-24) is the result of a tool the <em>caller</em> ran, sent back so
 * the model can continue. The gateway never runs a tool; it treats a TOOL turn's content as untrusted input, the
 * same as a USER turn: screened for injection and masked before anything else sees it.
 */
public enum MessageRole {
    SYSTEM,
    USER,
    ASSISTANT,
    TOOL
}

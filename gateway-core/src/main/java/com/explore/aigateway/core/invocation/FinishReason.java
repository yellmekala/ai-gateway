// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.invocation;

/**
 * Why the model stopped. {@link #TOOL_CALLS} (D1.3.1) means it asked the caller to run one or more of the offered
 * tools; the calls are on {@link CompletionResult#toolCalls()} and the caller decides whether to run them.
 */
public enum FinishReason {
    STOP,
    LENGTH,
    CONTENT_FILTER,
    TOOL_CALLS,
    OTHER
}

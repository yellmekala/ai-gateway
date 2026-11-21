// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.invocation;

import java.util.Objects;

/**
 * Token counts for one call. {@code inputTokens} includes {@code cachedInputTokens}: providers report
 * cached prompt tokens as a subset of prompt tokens, and the cost engine prices the difference.
 */
public record UsageReport(int inputTokens, int outputTokens, int cachedInputTokens, UsageSource source) {

    public UsageReport {
        if (inputTokens < 0 || outputTokens < 0 || cachedInputTokens < 0) {
            throw new IllegalArgumentException("token counts cannot be negative");
        }
        if (cachedInputTokens > inputTokens) {
            throw new IllegalArgumentException("cached input tokens are a subset of input tokens");
        }
        Objects.requireNonNull(source, "source");
    }

    public int totalTokens() {
        return inputTokens + outputTokens;
    }
}

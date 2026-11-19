// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.invocation;

import java.math.BigDecimal;
import java.util.List;

/**
 * Generation parameters that change what the model returns.
 * <p>
 * Temperature and top-p are {@link BigDecimal} rather than {@code double} so that two requests
 * which "look" identical produce the same fingerprint and, later, the same cache key. A double that
 * prints as 0.7 can carry different bits depending on how it was parsed.
 */
public record GenerationSettings(BigDecimal temperature,
                                 BigDecimal topP,
                                 Integer maxOutputTokens,
                                 List<String> stopSequences,
                                 Long seed) {

    public static final GenerationSettings DEFAULTS =
            new GenerationSettings(null, null, null, List.of(), null);

    public GenerationSettings {
        stopSequences = stopSequences == null ? List.of() : List.copyOf(stopSequences);
        if (maxOutputTokens != null && maxOutputTokens <= 0) {
            throw new IllegalArgumentException("maxOutputTokens must be positive");
        }
    }
}

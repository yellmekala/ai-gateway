// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.cache;

import java.time.Instant;
import java.util.Objects;

/**
 * A stored answer: the output and the model that produced it, nothing else. Usage is not stored:
 * a cache hit consumes no provider tokens and its ledger row says so.
 */
public record CachedResponse(String output, String modelKey, Instant createdAt) {

    public CachedResponse {
        Objects.requireNonNull(output, "output");
        Objects.requireNonNull(modelKey, "modelKey");
        Objects.requireNonNull(createdAt, "createdAt");
    }

    @Override
    public String toString() {
        return "CachedResponse[modelKey=" + modelKey + ", output=<redacted>]";
    }
}

// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.cache;

/**
 * Turns text into a vector for the semantic cache. Entries are versioned by {@link #model()}: a
 * vector from one embedding model is meaningless next to a vector from another, so a lookup only
 * ever compares like with like.
 */
public interface EmbeddingProvider {

    int DIMENSIONS = 1536;

    String model();

    /** A unit-length vector of {@link #DIMENSIONS} components. */
    float[] embed(String text);
}

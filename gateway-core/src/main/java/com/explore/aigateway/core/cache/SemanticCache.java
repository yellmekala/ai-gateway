// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.cache;

import com.explore.aigateway.core.invocation.TaskClass;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * Similarity lookup over encrypted entries. The tenant filter is part of the vector query itself,
 * before ordering, never applied to results afterwards: the nearest neighbours of a query may all
 * belong to another tenant, and post-filtering would then return nothing, or worse.
 */
public interface SemanticCache {

    record Query(String tenantId, TaskClass taskClass, String modelKey, String contextDigest, String embeddingModel,
                 float[] vector, BigDecimal threshold) {
        public Query {
            Objects.requireNonNull(tenantId, "tenantId");
            Objects.requireNonNull(vector, "vector");
            Objects.requireNonNull(threshold, "threshold");
        }
    }

    record Hit(CachedResponse response, BigDecimal similarity) {
    }

    /**
     * {@code requestText} is minimised: the final user message only, which is what was embedded. It
     * is stored encrypted, for purge and review, and never logged.
     */
    record Entry(String tenantId, TaskClass taskClass, String modelKey, String contextDigest, String embeddingModel,
                 BigDecimal threshold, String requestText, CachedResponse response, float[] vector,
                 Instant expiresAt) {

        @Override
        public String toString() {
            return "SemanticCache.Entry[tenantId=" + tenantId + ", taskClass=" + taskClass + ", text=<redacted>]";
        }
    }

    Optional<Hit> lookup(Query query);

    void store(Entry entry);

    long purgeTenant(String tenantId);
}

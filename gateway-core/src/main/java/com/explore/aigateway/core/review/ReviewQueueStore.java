// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.review;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The review queue. Every method takes the tenant: another tenant's item is simply not found.
 * {@link #append} joins the caller's transaction, so an item exists only if its ledger row does.
 */
public interface ReviewQueueStore {

    /** For wiring without a database (unit tests): queues nothing. */
    ReviewQueueStore NONE = new ReviewQueueStore() {
        @Override
        public void append(ReviewItem item) {
        }

        @Override
        public List<ReviewItem> list(String tenantId, ReviewStatus status, int limit) {
            return List.of();
        }

        @Override
        public Optional<ReviewItem> find(String tenantId, UUID id) {
            return Optional.empty();
        }

        @Override
        public boolean decide(String tenantId, UUID id, ReviewStatus decision, ReviewLabel label, String reviewer,
                              Instant at) {
            return false;
        }
    };

    void append(ReviewItem item);

    /** Newest first; {@code status} null means any. */
    List<ReviewItem> list(String tenantId, ReviewStatus status, int limit);

    Optional<ReviewItem> find(String tenantId, UUID id);

    /** Records the decision only if the item is still PENDING; false if another decision got there first. */
    boolean decide(String tenantId, UUID id, ReviewStatus decision, ReviewLabel label, String reviewer, Instant at);
}

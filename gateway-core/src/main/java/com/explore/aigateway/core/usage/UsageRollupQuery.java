// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.usage;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Usage rolled up from the ledger with SQL (plan 8.2, ADR-9). Useful without a broker, and the reference the
 * Kafka-fed aggregator is checked against: the ledger answers any question where correctness matters, the
 * aggregator is eventually correct.
 * <p>
 * Tenant-scoped in the signature, like every repository read.
 */
public interface UsageRollupQuery {

    List<Bucket> rollup(String tenantId, Instant from, Instant to, Granularity granularity);

    enum Granularity {
        HOUR(Duration.ofDays(31)),
        DAY(Duration.ofDays(366));

        /** The widest range one query may cover at this granularity, so a request cannot scan the ledger's life. */
        private final Duration maxRange;

        Granularity(Duration maxRange) {
            this.maxRange = maxRange;
        }

        public Duration maxRange() {
            return maxRange;
        }
    }

    /**
     * One bucket for one model and one status. {@code estimatedCalls} counts rows whose usage is labelled
     * {@code ESTIMATED}, so a reader can see how much of the cost is the gateway's estimate rather than the
     * provider's figure. {@code modelKey} is empty for rows that never reached a model (a block, say).
     */
    record Bucket(Instant bucketStart, String modelKey, String status, long calls, long inputTokens,
                  long outputTokens, BigDecimal actualCostUsd, long estimatedCalls) {
        public Bucket {
            Objects.requireNonNull(bucketStart, "bucketStart");
            Objects.requireNonNull(modelKey, "modelKey");
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(actualCostUsd, "actualCostUsd");
        }
    }
}

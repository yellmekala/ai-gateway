// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.ledger;

import com.explore.aigateway.core.invocation.ExecutionCertainty;
import com.explore.aigateway.core.invocation.InvocationStatus;
import com.explore.aigateway.core.invocation.TaskClass;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * A bounded, tenant-scoped read of the ledger for people (the console's explorer), separate from {@link LedgerStore}
 * so the append-only store keeps its small surface.
 * <p>
 * Every bound is applied here, not left to a caller: a time range that cannot exceed {@link #MAX_RANGE}, a page size
 * that cannot exceed {@link #MAX_PAGE}, and a keyset cursor, so no request scans the ledger's life or pages by
 * offset. The tenant is part of the query object, never a separate argument a caller could forget.
 */
public interface LedgerSearch {

    /** The widest range one query may cover. */
    Duration MAX_RANGE = Duration.ofDays(31);
    int MAX_PAGE = 200;

    Page search(Query query);

    /**
     * @param statuses empty means every status
     * @param after    the last row of the previous page, or null for the first page
     */
    record Query(String tenantId, Set<InvocationStatus> statuses, Instant from, Instant to, int limit, Cursor after) {
        public Query {
            Objects.requireNonNull(tenantId, "tenantId");
            Objects.requireNonNull(from, "from");
            Objects.requireNonNull(to, "to");
            statuses = statuses == null ? Set.of() : Set.copyOf(statuses);
            if (!from.isBefore(to)) {
                throw new IllegalArgumentException("from must be before to");
            }
            if (Duration.between(from, to).compareTo(MAX_RANGE) > 0) {
                throw new IllegalArgumentException("range is wider than " + MAX_RANGE.toDays() + " days");
            }
            if (limit < 1 || limit > MAX_PAGE) {
                throw new IllegalArgumentException("limit must be between 1 and " + MAX_PAGE);
            }
        }
    }

    /** Newest first; a row sorts after another if it is older, or the same instant with a smaller id. */
    record Cursor(Instant createdAt, UUID id) {
        public Cursor {
            Objects.requireNonNull(createdAt, "createdAt");
            Objects.requireNonNull(id, "id");
        }
    }

    /** The row as a person may see it: identifiers, numbers and enums, never text. */
    record Row(UUID id, UUID correlationId, TaskClass taskClass, InvocationStatus status, String modelKey,
               String provider, Integer inputTokens, Integer outputTokens, BigDecimal actualCostUsd,
               ExecutionCertainty executionCertainty, String cacheTier, boolean fallback, int gatewayLatencyMs,
               Instant createdAt) {
    }

    /** {@code next} is null on the last page. */
    record Page(List<Row> rows, Cursor next) {
        public Page {
            rows = List.copyOf(rows);
        }
    }
}

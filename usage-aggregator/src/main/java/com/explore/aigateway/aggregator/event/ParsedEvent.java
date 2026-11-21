// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.aggregator.event;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * An event as the aggregator understands it: only what rollups need. Anything else in the payload is ignored,
 * which is what lets the producer add optional fields within a version (EVENTS.md section 7).
 * <p>
 * {@code status} and {@code usageSource} are kept as the raw strings the producer sent. The producer's enums will
 * gain values as phases land; a consumer that switched on them would break on the first new one, so an unknown
 * value is recorded under its own name and never classified.
 */
public record ParsedEvent(UUID eventId, String eventType, int schemaVersion, String tenantId, Instant occurredAt,
                          Instant producedAt, Call call) {

    /** The part of {@code gateway.call.recorded} the rollups use. Absent numbers are zero, as in the ledger rollup. */
    public record Call(String status, String modelKey, long inputTokens, long outputTokens,
                       BigDecimal actualCostUsd, boolean estimated) {
    }
}

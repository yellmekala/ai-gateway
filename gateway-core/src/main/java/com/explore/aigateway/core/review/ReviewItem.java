// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.review;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * One high-risk or sensitive call waiting for a person (D1.2.4). It points at the call (ledger id, correlation id,
 * prompt id, version and hash) and says why it was queued (reasons, risk score, sensitivity level, detector types and
 * counts). There is deliberately no field for prompt or response text: the reviewer works from this metadata and,
 * for a registry prompt, the stored template. Free text is not accepted on a decision either.
 */
public record ReviewItem(UUID id,
                         String tenantId,
                         String callerSubject,
                         UUID ledgerId,
                         UUID correlationId,
                         String promptId,
                         Integer promptVersion,
                         String promptHash,
                         java.util.List<ReviewReason> reasons,
                         BigDecimal riskScore,
                         String riskAction,
                         String dataSensitivity,
                         Map<String, Integer> detectorCounts,
                         ReviewStatus status,
                         ReviewLabel label,
                         String reviewer,
                         Instant createdAt,
                         Instant decidedAt) {

    public ReviewItem {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(callerSubject, "callerSubject");
        Objects.requireNonNull(ledgerId, "ledgerId");
        Objects.requireNonNull(correlationId, "correlationId");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(createdAt, "createdAt");
        if (reasons == null || reasons.isEmpty()) {
            throw new IllegalArgumentException("a review item needs at least one reason");
        }
        reasons = java.util.List.copyOf(reasons);
        detectorCounts = detectorCounts == null ? Map.of() : Map.copyOf(detectorCounts);
    }

    public static ReviewItem pending(UUID ledgerId, String tenantId, String callerSubject, UUID correlationId,
                                     String promptId, Integer promptVersion, String promptHash,
                                     java.util.List<ReviewReason> reasons, BigDecimal riskScore, String riskAction,
                                     String dataSensitivity, Map<String, Integer> detectorCounts, Instant now) {
        return new ReviewItem(UUID.randomUUID(), tenantId, callerSubject, ledgerId, correlationId, promptId,
                promptVersion, promptHash, reasons, riskScore, riskAction, dataSensitivity, detectorCounts,
                ReviewStatus.PENDING, null, null, now, null);
    }
}

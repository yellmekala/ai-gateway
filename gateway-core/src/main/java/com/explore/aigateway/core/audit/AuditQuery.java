// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.audit;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Read port for the security auditor (D1.2.3): registry and operator actions ({@code audit_event}) and screening
 * decisions ({@code security_audit}). Every read is scoped to one tenant inside the query. Neither table holds prompt
 * or response text, so neither can return it.
 */
public interface AuditQuery {

    int MAX_LIMIT = 500;
    Duration MAX_SPAN = Duration.ofDays(31);

    /** A bounded read: one tenant, a window of at most {@link #MAX_SPAN}, at most {@link #MAX_LIMIT} rows. */
    record Window(String tenantId, Instant from, Instant to, int limit) {

        public Window {
            Objects.requireNonNull(tenantId, "tenantId");
            if (from == null || to == null || !from.isBefore(to)) {
                throw new IllegalArgumentException("from must be before to");
            }
            if (Duration.between(from, to).compareTo(MAX_SPAN) > 0) {
                throw new IllegalArgumentException("the window is at most 31 days");
            }
            if (limit < 1 || limit > MAX_LIMIT) {
                throw new IllegalArgumentException("limit is between 1 and " + MAX_LIMIT);
            }
        }
    }

    /** One administrative fact. {@code details} holds ids, versions, checksums and reason codes only. */
    record AuditRecord(UUID id, String actor, String action, String targetType, String targetId,
                       Map<String, Object> details, Instant createdAt) {
    }

    /** One screening decision: detector type, match count, score and action. Never the matched value. */
    record PolicyDecision(UUID id, String subject, UUID correlationId, String detectorType, int matchCount,
                          BigDecimal riskScore, String action, Instant createdAt) {
    }

    /** Newest first. */
    List<AuditRecord> auditEvents(Window window);

    /** Newest first. */
    List<PolicyDecision> policyDecisions(Window window);
}

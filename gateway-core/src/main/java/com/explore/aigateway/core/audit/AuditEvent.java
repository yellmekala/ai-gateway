// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.audit;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * An administrative fact: who did what to which registry object, and when.
 * <p>
 * {@code details} holds identifiers, versions, checksums and reason codes. Never prompt text:
 * audit rows are kept as long as the ledger and read by the same people.
 */
public record AuditEvent(UUID id,
                         String tenantId,
                         String actor,
                         AuditAction action,
                         String targetType,
                         String targetId,
                         Map<String, Object> details,
                         Instant createdAt) {

    public AuditEvent {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(actor, "actor");
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(targetType, "targetType");
        Objects.requireNonNull(targetId, "targetId");
        Objects.requireNonNull(createdAt, "createdAt");
        details = details == null ? Map.of() : Map.copyOf(details);
    }
}

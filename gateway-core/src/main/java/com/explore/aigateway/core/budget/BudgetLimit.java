// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.budget;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

/**
 * A tenant's limit for one window. Either bound may be null, meaning "not limited on this axis", but
 * not both: a limit that limits nothing is a configuration mistake, not a policy.
 */
public record BudgetLimit(String tenantId,
                          Long tokenLimit,
                          BigDecimal costCeilingUsd,
                          int windowSeconds,
                          Enforcement enforcement,
                          String updatedBy,
                          Instant updatedAt) {

    public BudgetLimit {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(enforcement, "enforcement");
        Objects.requireNonNull(updatedBy, "updatedBy");
        Objects.requireNonNull(updatedAt, "updatedAt");
        if (tokenLimit == null && costCeilingUsd == null) {
            throw new IllegalArgumentException("a budget limit needs a token limit, a cost ceiling, or both");
        }
        if (tokenLimit != null && tokenLimit < 0) {
            throw new IllegalArgumentException("tokenLimit cannot be negative");
        }
        if (costCeilingUsd != null && costCeilingUsd.signum() < 0) {
            throw new IllegalArgumentException("costCeilingUsd cannot be negative");
        }
        if (windowSeconds < 60 || windowSeconds > 31 * 86_400) {
            throw new IllegalArgumentException("windowSeconds must be between one minute and 31 days");
        }
    }

    /** The configured default, applied to a tenant that has no row of its own. */
    public BudgetLimit forTenant(String tenant) {
        return new BudgetLimit(tenant, tokenLimit, costCeilingUsd, windowSeconds, enforcement, updatedBy, updatedAt);
    }
}

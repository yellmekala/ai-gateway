// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.ops;

import com.explore.aigateway.core.budget.BudgetProjection;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.stereotype.Component;

/**
 * Not ready when the budget projection cannot be reached (ADR-3). Every governed call would be
 * refused with GOVERNANCE_UNAVAILABLE, so the load balancer should send traffic elsewhere.
 * The cache has no indicator on purpose: it fails open and a cache outage is not a reason to stop.
 * Readiness group only, never liveness: restarting the pod would not bring Redis back.
 */
@Component("budget")
public class BudgetReadinessIndicator implements HealthIndicator {

    private final BudgetProjection projection;

    public BudgetReadinessIndicator(BudgetProjection projection) {
        this.projection = projection;
    }

    @Override
    public Health health() {
        return projection.reachable()
                ? Health.up().build()
                : Health.down().withDetail("reason", "budget projection unreachable; calls fail closed").build();
    }
}

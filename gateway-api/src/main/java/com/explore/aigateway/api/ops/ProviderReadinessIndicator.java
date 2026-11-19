// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.ops;

import com.explore.aigateway.core.routing.ModelRouter;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.List;

/**
 * Readiness needs at least one model that can take a call, never all of them (ADR-14).
 * <p>
 * Requiring every configured model would turn a planned failover into an outage. "Can take a call"
 * is the router's own eligibility test: in the catalogue, not retired, its provider wired here, and
 * a price in force. A deployment that cannot price a call is not ready to make one. A model whose
 * circuit is open does not count (Phase 4). Contributes to the readiness group only, never to liveness.
 */
@Component("providers")
public class ProviderReadinessIndicator implements HealthIndicator {

    private final ModelRouter router;
    private final Clock clock;
    private final com.explore.aigateway.api.resilience.ModelGuards guards;

    public ProviderReadinessIndicator(ModelRouter router, Clock clock,
                                      com.explore.aigateway.api.resilience.ModelGuards guards) {
        this.router = router;
        this.clock = clock;
        this.guards = guards;
    }

    @Override
    public Health health() {
        List<String> eligible = router.eligibleModels(clock.instant()).stream()
                .filter(guards::accepting)
                .toList();
        if (eligible.isEmpty()) {
            return Health.down().withDetail("reason", "no configured model is eligible").build();
        }
        return Health.up().withDetail("eligible", eligible.size()).build();
    }
}

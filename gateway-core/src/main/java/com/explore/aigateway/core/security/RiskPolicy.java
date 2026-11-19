// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.security;

import java.math.BigDecimal;
import java.util.Map;

/**
 * Turns a risk score into an action, per tenant. A tenant with no entry gets the default. Thresholds
 * are inclusive: a score equal to {@code blockAt} blocks.
 */
public final class RiskPolicy {

    public record Thresholds(BigDecimal annotateAt, BigDecimal blockAt) {

        public Thresholds {
            if (annotateAt.signum() < 0 || blockAt.compareTo(BigDecimal.ONE) > 0 || annotateAt.compareTo(blockAt) > 0) {
                throw new IllegalArgumentException("need 0 <= annotateAt <= blockAt <= 1");
            }
        }
    }

    private final Thresholds defaults;
    private final Map<String, Thresholds> perTenant;

    public RiskPolicy(Thresholds defaults, Map<String, Thresholds> perTenant) {
        this.defaults = defaults;
        this.perTenant = perTenant == null ? Map.of() : Map.copyOf(perTenant);
    }

    public RiskAction decide(String tenantId, BigDecimal score) {
        Thresholds t = perTenant.getOrDefault(tenantId, defaults);
        if (score.compareTo(t.blockAt()) >= 0 && score.signum() > 0) {
            return RiskAction.BLOCK;
        }
        if (score.signum() > 0 && score.compareTo(t.annotateAt()) >= 0) {
            return RiskAction.ANNOTATE;
        }
        return RiskAction.ALLOW;
    }
}

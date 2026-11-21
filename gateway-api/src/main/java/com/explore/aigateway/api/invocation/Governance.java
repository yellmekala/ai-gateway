// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.invocation;

import com.explore.aigateway.api.config.GatewayProperties;
import com.explore.aigateway.api.resilience.ModelGuards;
import com.explore.aigateway.core.budget.BudgetGate;
import com.explore.aigateway.core.budget.BudgetStore;
import com.explore.aigateway.core.cache.EmbeddingProvider;
import com.explore.aigateway.core.cache.ResponseCache;
import com.explore.aigateway.core.cache.SemanticCache;
import com.explore.aigateway.core.cache.SemanticCachePolicy;
import com.explore.aigateway.core.concurrency.TenantConcurrencyLimiter;
import com.explore.aigateway.core.security.RequestScreen;
import com.explore.aigateway.core.sensitivity.SensitivityClassifier;
import com.explore.aigateway.core.security.SecurityAuditStore;

import java.time.Duration;
import java.util.Objects;

/**
 * The Phase 4 and 5 controls the invocation flow consults, grouped so the service constructor stays
 * readable. Every member is required: there is no "budget off" mode outside a test double.
 */
public record Governance(BudgetGate budget,
                         BudgetStore budgetStore,
                         ResponseCache cache,
                         SemanticCache semanticCache,
                         EmbeddingProvider embeddings,
                         SemanticCachePolicy semanticPolicy,
                         Duration semanticTtl,
                         TenantConcurrencyLimiter tenantLimiter,
                         ModelGuards guards,
                         Duration callDeadline,
                         RequestScreen screen,
                         com.explore.aigateway.core.ratelimit.RateLimiterPort rateLimiter,
                         SecurityAuditStore securityAudit,
                         GatewayProperties.Streaming streaming,
                         SensitivityClassifier sensitivity) {

    public Governance {
        Objects.requireNonNull(budget, "budget");
        Objects.requireNonNull(budgetStore, "budgetStore");
        Objects.requireNonNull(cache, "cache");
        Objects.requireNonNull(semanticCache, "semanticCache");
        Objects.requireNonNull(embeddings, "embeddings");
        Objects.requireNonNull(semanticPolicy, "semanticPolicy");
        Objects.requireNonNull(semanticTtl, "semanticTtl");
        Objects.requireNonNull(tenantLimiter, "tenantLimiter");
        Objects.requireNonNull(guards, "guards");
        Objects.requireNonNull(callDeadline, "callDeadline");
        Objects.requireNonNull(screen, "screen");
        Objects.requireNonNull(rateLimiter, "rateLimiter");
        Objects.requireNonNull(securityAudit, "securityAudit");
        Objects.requireNonNull(streaming, "streaming");
        Objects.requireNonNull(sensitivity, "sensitivity");
    }
}

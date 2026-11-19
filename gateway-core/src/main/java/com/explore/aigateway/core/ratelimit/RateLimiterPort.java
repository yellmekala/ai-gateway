// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.ratelimit;

/**
 * Per-tenant request-rate limiting (plan 13.5, ADR-21). The per-replica {@link TenantRateLimiter} is the default; an
 * adapter may share a tenant's rate across replicas. Rate limiting protects capacity and spends no money, so an
 * implementation that depends on another system must fall back to a local limit when that system is unavailable,
 * rather than refuse every request. This is deliberately the opposite of the budget (ADR-3).
 */
public interface RateLimiterPort {

    TenantRateLimiter.Decision tryAcquire(String tenantId);
}

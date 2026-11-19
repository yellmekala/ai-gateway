// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.cache;

import java.util.Optional;

/**
 * The exact-match response cache, L1 then L2.
 * <p>
 * Caches are the single documented exception to "no raw payload stored" (BRD section 7), and only
 * with their controls: tenant-namespaced keys, short TTL, encrypted at rest, excluded from backups,
 * purgeable per tenant, never an audit source.
 * <p>
 * Any failure surfaces as {@link CacheUnavailableException}. The caller treats it as a miss and
 * records {@link CacheTier#DEGRADED}: the cache fails open (ADR-3).
 */
public interface ResponseCache {

    record Hit(CachedResponse response, CacheTier tier) {
    }

    Optional<Hit> get(String tenantId, String key);

    void put(String tenantId, String key, CachedResponse response);

    /** @return how many entries were removed from the shared tier */
    long purgeTenant(String tenantId);
}

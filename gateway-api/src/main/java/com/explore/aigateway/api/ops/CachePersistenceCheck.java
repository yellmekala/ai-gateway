// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.ops;

import com.explore.aigateway.adapters.redis.RedisConnector;
import com.explore.aigateway.adapters.redis.RedisPersistenceInspector;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Looks at the cache Redis once at startup and warns if it persists to disk, because the cache
 * controls say cached content is excluded from backups. Advisory: it never fails the start and never
 * blocks on an unreachable Redis (the cache fails open, ADR-3).
 */
@Component
public class CachePersistenceCheck {

    private static final Logger log = LoggerFactory.getLogger(CachePersistenceCheck.class);

    private final RedisConnector cacheRedis;

    public CachePersistenceCheck(@Qualifier("cacheRedis") RedisConnector cacheRedis) {
        this.cacheRedis = cacheRedis;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void check() {
        RedisPersistenceInspector.inspect(cacheRedis).ifPresentOrElse(report -> {
            if (report.persistent()) {
                log.warn("The cache Redis persists to disk (snapshots={}, appendonly={}). Cached content is "
                        + "encrypted, but it would be written into Redis snapshots and backups, which the cache "
                        + "controls say it is excluded from. Run the cache instance with save \"\" and appendonly no.",
                        report.snapshots(), report.appendOnly());
            } else {
                log.info("The cache Redis does not persist to disk.");
            }
        }, () -> log.info("The cache Redis persistence setting could not be read (unreachable, or CONFIG is "
                + "restricted). Check it in the deployment."));
    }
}

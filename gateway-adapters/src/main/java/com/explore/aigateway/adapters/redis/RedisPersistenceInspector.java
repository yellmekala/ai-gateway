// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.redis;

import java.util.Map;
import java.util.Optional;

/**
 * Reports whether a Redis instance writes its data to disk.
 * <p>
 * Cached responses are stored encrypted, but the cache controls also say "excluded from backups"
 * (BRD section 7). Whether Redis snapshots or appends to disk is a deployment setting that code
 * cannot enforce. What code can do is look, and say so loudly at startup when the answer is not the
 * one the controls assume. The check is advisory: it never stops the application.
 * <p>
 * Managed Redis services often forbid {@code CONFIG}. Then the answer is unknown, and the deployment
 * has to be checked another way; this returns empty rather than guessing.
 */
public final class RedisPersistenceInspector {

    /** {@code snapshots}: periodic RDB saves are configured. {@code appendOnly}: the AOF is on. */
    public record Report(boolean snapshots, boolean appendOnly) {
        public boolean persistent() {
            return snapshots || appendOnly;
        }
    }

    private RedisPersistenceInspector() {
    }

    public static Optional<Report> inspect(RedisConnector redis) {
        try {
            Map<String, String> save = redis.strings().configGet("save");
            Map<String, String> aof = redis.strings().configGet("appendonly");
            String savePolicy = save.getOrDefault("save", "");
            return Optional.of(new Report(!savePolicy.isBlank(), "yes".equalsIgnoreCase(aof.get("appendonly"))));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }
}

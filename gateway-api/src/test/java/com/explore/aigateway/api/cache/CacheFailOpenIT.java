// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.cache;

import com.explore.aigateway.api.config.GatewayProperties;
import com.explore.aigateway.api.support.AbstractApiIT;
import com.explore.aigateway.api.support.TestTokens;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * Plan 4.2 (ADR-3). The cache Redis is genuinely unreachable here (nothing listens on its port);
 * the budget Redis is healthy. Calls still succeed, marked DEGRADED, and the replica stays ready.
 * The same outage on the budget side would refuse every call: the two namespaces fail in opposite
 * directions on purpose.
 */
@DisplayName("Cache fails open (plan 4.2, ADR-3)")
class CacheFailOpenIT extends AbstractApiIT {

    @DynamicPropertySource
    static void deadCache(DynamicPropertyRegistry registry) {
        registry.add("gateway.redis.cache-url", () -> "redis://127.0.0.1:1");
    }

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private GatewayProperties properties;

    @Test
    @DisplayName("guard: this context really has a dead cache and a live budget store")
    void theOutageIsReal() {
        // A fail-open test that runs against a healthy cache passes for the wrong reason. This pins
        // the precondition: the cache endpoint is the dead one, the budget endpoint is not.
        assertEquals("redis://127.0.0.1:1", properties.redis().cacheUrl());
        assertNotEquals(properties.redis().cacheUrl(), properties.redis().budgetUrl());
    }

    @Test
    @DisplayName("L2 unreachable: calls succeed marked DEGRADED; the in-process L1 still answers a repeat")
    void callsSucceedDegraded() {
        String tenant = "tenant-degraded-" + UUID.randomUUID();

        Reply first = chat(TestTokens.consumer(tenant), "k-" + UUID.randomUUID(), chatBody("same question"));
        assertEquals(200, first.status(), () -> "chat failed: " + first.body());
        assertEquals("OK", first.text("status"));
        assertEquals("DEGRADED", first.text("cache"));

        // L1 is written before L2 and does not depend on Redis, so the repeat is a hit, from L1.
        Reply repeat = chat(TestTokens.consumer(tenant), "k-" + UUID.randomUUID(), chatBody("same question"));
        assertEquals("CACHE_HIT_EXACT", repeat.text("status"));
        assertEquals("L1", repeat.text("cache"));

        Reply other = chat(TestTokens.consumer(tenant), "k-" + UUID.randomUUID(), chatBody("a different question"));
        assertEquals("OK", other.text("status"));
        assertEquals("DEGRADED", other.text("cache"));

        assertEquals(2, jdbc.queryForObject("""
                SELECT count(*) FROM invocation_ledger WHERE tenant_id = ? AND status = 'OK' AND cache_tier = 'DEGRADED'
                """, Integer.class, tenant), "CACHE_DEGRADED annotates the row; it is not a status of its own");
        assertEquals(1, jdbc.queryForObject("""
                SELECT count(*) FROM invocation_ledger WHERE tenant_id = ? AND status = 'CACHE_HIT_EXACT'
                   AND cache_tier = 'L1'
                """, Integer.class, tenant));
    }

    @Test
    @DisplayName("the replica stays ready: the cache is not a readiness dependency")
    void stillReady() {
        Reply ready = get("/actuator/health/readiness", null);
        assertEquals(200, ready.status());
        assertEquals("UP", ready.body().get("components").get("budget").get("status").asText());
    }
}

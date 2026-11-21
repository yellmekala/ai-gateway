// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.security;

import com.explore.aigateway.api.support.AbstractApiIT;
import com.explore.aigateway.api.support.TestTokens;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 5.7. Per-tenant rate limiting, independent of the budget. {@code tenant-throttled-*} have a bucket
 * of three that refills at one token per five seconds (application-it.yml); every other tenant has a
 * generous one.
 */
@DisplayName("Per-tenant rate limiting (plan 5.7)")
class RateLimitIT extends AbstractApiIT {

    @Autowired
    JdbcTemplate jdbc;

    private static String key() {
        return "key-" + UUID.randomUUID();
    }

    @Test
    @DisplayName("a burst is served, then the tenant is refused with 429 RATE_LIMITED and a Retry-After")
    void burstThenRefusal() {
        String token = TestTokens.consumer("tenant-throttled-burst");
        for (int i = 0; i < 3; i++) {
            assertEquals(200, chat(token, key(), chatBody("call " + i + " " + UUID.randomUUID())).status());
        }
        String refusedKey = key();
        Reply refused = chat(token, refusedKey, chatBody("one too many"));

        assertEquals(429, refused.status());
        assertEquals("RATE_LIMITED", refused.text("code"));
        long retryAfter = Long.parseLong(refused.headers().get("retry-after").get(0));
        assertTrue(retryAfter >= 1 && retryAfter <= 6, "about five seconds at 0.2 per second: " + retryAfter);
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM invocation_ledger WHERE idempotency_key = ?",
                Integer.class, refusedKey), "refused before the key was claimed: no ledger row, no idempotency row");
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM idempotency_record WHERE idempotency_key = ?",
                Integer.class, refusedKey));
    }

    @Test
    @DisplayName("the limit is per tenant: a throttled tenant does not slow another")
    void tenantsAreIndependent() {
        String throttled = TestTokens.consumer("tenant-throttled-isolation");
        for (int i = 0; i < 5; i++) {
            chat(throttled, key(), chatBody("drain " + i + " " + UUID.randomUUID()));
        }
        assertEquals(429, chat(throttled, key(), chatBody("still throttled")).status());

        for (int i = 0; i < 10; i++) {
            assertEquals(200, chat(TestTokens.consumer("tenant-free"), key(), chatBody("fine " + i + " " + UUID.randomUUID())).status());
        }
    }

    @Test
    @DisplayName("rate and budget are separate controls with separate refusals")
    void independentOfBudget() {
        // Out of budget, well within rate: refused by the budget, with its own code.
        String tenant = "tenant-poor-" + UUID.randomUUID().toString().substring(0, 8);
        Reply set = put("/api/v1/admin/budgets/" + tenant, TestTokens.token("ops", "op-1", java.util.List.of("GATEWAY_OPERATOR")),
                Map.of("tokenLimit", 1, "windowSeconds", 86400, "enforcement", "HARD_STOP"));
        assertEquals(200, set.status());
        Reply poor = chat(TestTokens.consumer(tenant), key(), chatBody("no budget " + UUID.randomUUID()));
        assertEquals(429, poor.status());
        assertEquals("BUDGET_BLOCKED", poor.text("code"));

        // Out of rate, full budget: refused by the rate limiter, with its own code.
        String throttled = TestTokens.consumer("tenant-throttled-budget");
        for (int i = 0; i < 4; i++) {
            chat(throttled, key(), chatBody("burn " + i + " " + UUID.randomUUID()));
        }
        Reply fast = chat(throttled, key(), chatBody("too fast"));
        assertEquals(429, fast.status());
        assertEquals("RATE_LIMITED", fast.text("code"));
    }
}

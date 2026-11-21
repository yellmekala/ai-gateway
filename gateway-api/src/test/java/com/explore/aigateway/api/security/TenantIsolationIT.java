// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.security;

import com.explore.aigateway.api.support.AbstractApiIT;
import com.explore.aigateway.api.support.TestTokens;
import com.explore.aigateway.core.ledger.LedgerStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * RELEASE-BLOCKING. Never delete or weaken these tests.
 * <p>
 * Cross-tenant access must look exactly like a missing resource: 404, same error code, same body
 * shape. A 403 would tell the caller the id exists.
 */
@DisplayName("Tenant isolation (plan 1.5, release-blocking)")
class TenantIsolationIT extends AbstractApiIT {

    @Autowired
    LedgerStore ledgerStore;

    @Test
    @DisplayName("tenant B reading tenant A's invocation gets the same 404 as a random id")
    void crossTenantReadIs404() {
        Reply created = chat(TestTokens.consumer("tenant-a"), "iso-" + UUID.randomUUID(), chatBody("hello"));
        assertEquals(200, created.status());
        String id = created.text("invocationId");

        Reply own = get("/api/v1/invocations/" + id, TestTokens.consumer("tenant-a"));
        Reply other = get("/api/v1/invocations/" + id, TestTokens.consumer("tenant-b"));
        Reply random = get("/api/v1/invocations/" + UUID.randomUUID(), TestTokens.consumer("tenant-b"));

        assertEquals(200, own.status());
        assertEquals(id, own.text("invocationId"));
        assertEquals(404, other.status());
        assertEquals(404, random.status());
        assertEquals(random.text("code"), other.text("code"));
        assertEquals(random.text("message"), other.text("message"));
    }

    @Test
    @DisplayName("an operator of tenant B cannot read tenant A either")
    void operatorIsTenantScopedToo() {
        Reply created = chat(TestTokens.consumer("tenant-a"), "iso-" + UUID.randomUUID(), chatBody("hello"));
        Reply operator = get("/api/v1/invocations/" + created.text("invocationId"),
                TestTokens.token("tenant-b", "ops-b", List.of("GATEWAY_OPERATOR")));
        assertEquals(404, operator.status());
    }

    @Test
    @DisplayName("the same idempotency key in two tenants is two independent requests")
    void idempotencyKeysAreTenantScoped() {
        String shared = "shared-" + UUID.randomUUID();
        Reply a = chat(TestTokens.consumer("tenant-a"), shared, chatBody("first body"));
        Reply b = chat(TestTokens.consumer("tenant-b"), shared, chatBody("a different body"));

        assertEquals(200, a.status());
        assertEquals(200, b.status(), "tenant B must not see tenant A's key as a reuse");
        assertEquals("OK", b.text("status"));
    }

    @Test
    @DisplayName("the store itself cannot return another tenant's row")
    void storeIsTenantScoped() {
        Reply created = chat(TestTokens.consumer("tenant-a"), "iso-" + UUID.randomUUID(), chatBody("hello"));
        UUID id = UUID.fromString(created.text("invocationId"));
        assertTrue(ledgerStore.findById("tenant-a", id).isPresent());
        assertTrue(ledgerStore.findById("tenant-b", id).isEmpty());
    }
}

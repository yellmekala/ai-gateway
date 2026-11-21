// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.invocation;

import com.explore.aigateway.api.error.GatewayException;
import com.explore.aigateway.core.invocation.TaskClass;
import com.explore.aigateway.core.tenant.TenantContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Plan 4.8 (FLOWS.md flows 1 and 2). Budget eligibility is checked before the cache, so quota is
 * never silently elastic for cached traffic; the reservation is taken only after a miss, so a hit
 * never writes one. The orchestration records each control as it is consulted.
 */
@DisplayName("Eligibility before cache, reservation after the miss (plan 4.8)")
class ReservationOrderingTest {

    private static final TenantContext TENANT = new TenantContext("tenant-ledger", "user-1", Set.of());

    @Test
    @DisplayName("miss: eligibility, then cache, then reserve, then settle")
    void missPath() {
        LedgerCompletenessTest.Fixture f = new LedgerCompletenessTest.Fixture();
        f.service.invoke(TENANT, "key-miss", LedgerCompletenessTest.command("first time"));
        assertEquals(List.of("eligibility", "cache", "reserve", "settle"), f.gov.calls);
    }

    @Test
    @DisplayName("hit: eligibility, then cache, and nothing else; no reservation is ever taken")
    void hitPath() {
        LedgerCompletenessTest.Fixture f = new LedgerCompletenessTest.Fixture();
        f.service.invoke(TENANT, "key-a", LedgerCompletenessTest.command("same question"));
        f.gov.calls.clear();
        f.service.invoke(TENANT, "key-b", LedgerCompletenessTest.command("same question"));
        assertEquals(List.of("eligibility", "cache"), f.gov.calls);
    }

    @Test
    @DisplayName("over the limit: refused at eligibility, even though the answer is cached")
    void blockedBeforeCache() {
        LedgerCompletenessTest.Fixture f = new LedgerCompletenessTest.Fixture();
        f.service.invoke(TENANT, "key-warm", LedgerCompletenessTest.command("cached answer"));
        f.gov.store.settledTokens = 10_000_000;
        f.gov.projection.snapshots.clear();
        f.gov.calls.clear();

        assertThrows(GatewayException.class,
                () -> f.service.invoke(TENANT, "key-over", LedgerCompletenessTest.command("cached answer")));
        assertEquals(List.of("eligibility"), f.gov.calls, "the cache was never consulted");
    }

    @Test
    @DisplayName("semantic opt-in: exact cache, then semantic, both before any reservation")
    void semanticBeforeReserve() {
        LedgerCompletenessTest.Fixture f = new LedgerCompletenessTest.Fixture(List.of("stub-echo"),
                Set.of(TaskClass.SUMMARY), 1_000_000);
        f.service.invoke(TENANT, "key-s", LedgerCompletenessTest.command("summarise the day"));
        assertEquals(List.of("eligibility", "cache", "semantic", "reserve", "settle"), f.gov.calls);
    }
}

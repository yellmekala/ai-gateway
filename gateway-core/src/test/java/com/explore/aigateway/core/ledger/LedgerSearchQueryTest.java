// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.ledger;

import com.explore.aigateway.core.invocation.InvocationStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@DisplayName("Ledger search bounds (plan 9.4)")
class LedgerSearchQueryTest {

    private static final Instant T = Instant.parse("2026-11-10T00:00:00Z");

    @Test
    @DisplayName("31 days is allowed, a second more is not")
    void rangeBound() {
        assertDoesNotThrow(() -> new LedgerSearch.Query("t", Set.of(), T, T.plus(LedgerSearch.MAX_RANGE), 10, null));
        assertThrows(IllegalArgumentException.class,
                () -> new LedgerSearch.Query("t", Set.of(), T, T.plus(LedgerSearch.MAX_RANGE).plusSeconds(1), 10, null));
    }

    @Test
    @DisplayName("an empty or reversed range is refused")
    void reversed() {
        assertThrows(IllegalArgumentException.class, () -> new LedgerSearch.Query("t", null, T, T, 10, null));
        assertThrows(IllegalArgumentException.class,
                () -> new LedgerSearch.Query("t", null, T, T.minus(Duration.ofSeconds(1)), 10, null));
    }

    @Test
    @DisplayName("page size is between 1 and 200")
    void pageBound() {
        assertThrows(IllegalArgumentException.class, () -> new LedgerSearch.Query("t", null, T, T.plusSeconds(1), 0, null));
        assertThrows(IllegalArgumentException.class,
                () -> new LedgerSearch.Query("t", null, T, T.plusSeconds(1), LedgerSearch.MAX_PAGE + 1, null));
        assertDoesNotThrow(() -> new LedgerSearch.Query("t", null, T, T.plusSeconds(1), LedgerSearch.MAX_PAGE, null));
    }

    @Test
    @DisplayName("the tenant is required and the status set is copied, not shared")
    void tenantAndStatuses() {
        assertThrows(NullPointerException.class, () -> new LedgerSearch.Query(null, null, T, T.plusSeconds(1), 1, null));
        Set<InvocationStatus> statuses = new HashSet<>(Set.of(InvocationStatus.OK));
        LedgerSearch.Query q = new LedgerSearch.Query("t", statuses, T, T.plusSeconds(1), 1, null);
        statuses.add(InvocationStatus.RISK_BLOCKED);
        assertEquals(Set.of(InvocationStatus.OK), q.statuses());
    }
}

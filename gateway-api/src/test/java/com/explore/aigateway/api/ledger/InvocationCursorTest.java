// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.ledger;

import com.explore.aigateway.core.ledger.LedgerSearch;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

@DisplayName("Explorer cursor codec")
class InvocationCursorTest {

    @Test
    @DisplayName("round-trips at microsecond precision, the ledger's precision")
    void roundTrip() {
        LedgerSearch.Cursor c = new LedgerSearch.Cursor(Instant.parse("2026-11-10T08:15:30.123456Z"), UUID.randomUUID());
        assertEquals(c, InvocationQueryController.decode(InvocationQueryController.encode(c)));
        assertNull(InvocationQueryController.encode(null));
        assertNull(InvocationQueryController.decode(null));
    }

    @Test
    @DisplayName("malformed cursors are refused")
    void malformed() {
        for (String bad : new String[]{"x", "_" + UUID.randomUUID(), "12_notauuid", "abc_" + UUID.randomUUID(),
                "1".repeat(70)}) {
            assertThrows(IllegalArgumentException.class, () -> InvocationQueryController.decode(bad), bad);
        }
    }
}

// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.cost;

import com.explore.aigateway.core.pricing.PriceEntry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Plan 3.3. The prices here are invented round numbers, not anyone's real price list.
 */
@DisplayName("Cost arithmetic (plan 3.3)")
class CostArithmeticTest {

    private static PriceEntry price(String input, String output, String cached) {
        return new PriceEntry(UUID.randomUUID(), "m", "test-v1", "global", new BigDecimal(input),
                new BigDecimal(output), cached == null ? null : new BigDecimal(cached), Instant.EPOCH);
    }

    @Test
    @DisplayName("input, cached input and output are priced at their own rates")
    void separateRates() {
        PriceEntry p = price("0.00100000", "0.00400000", "0.00050000");
        // 1000 input of which 400 cached, 500 output:
        // 600 * 0.001 + 400 * 0.0005 + 500 * 0.004 = 0.6 + 0.2 + 2.0 = 2.8 per 1000 tokens -> 0.0028
        Cost cost = CostEngine.price(1000, 400, 500, p);
        assertEquals(new BigDecimal("0.00280000"), cost.amountUsd());
        assertEquals("test-v1", cost.pricingVersion());
        assertEquals("global", cost.region());
    }

    @Test
    @DisplayName("no cached rate means cached tokens are priced as ordinary input")
    void cachedFallsBackToInputRate() {
        PriceEntry p = price("0.00100000", "0.00400000", null);
        assertEquals(CostEngine.price(1000, 0, 0, p).amountUsd(), CostEngine.price(1000, 1000, 0, p).amountUsd());
    }

    @Test
    @DisplayName("rounding happens once, at the end, half-even to eight places")
    void roundsOnce() {
        // Each component alone is 0.000000005 (half a unit in the 8th place); rounded separately each
        // half-even rounds to 0, giving 0. Summed first, 0.00000001 is exact.
        PriceEntry p = price("0.00000500", "0.00000500", null);
        assertEquals(new BigDecimal("0.00000001"), CostEngine.price(1, 0, 1, p).amountUsd());
        assertEquals(8, CostEngine.price(1, 0, 1, p).amountUsd().scale());
    }

    @Test
    @DisplayName("a million small calls sum to exactly a million times one call")
    void noDriftInAggregate() {
        PriceEntry p = price("0.00015000", "0.00060000", "0.00007500");
        BigDecimal one = CostEngine.price(37, 10, 11, p).amountUsd();
        BigDecimal sum = BigDecimal.ZERO;
        for (int i = 0; i < 1_000_000; i++) {
            sum = sum.add(one);
        }
        assertEquals(one.multiply(BigDecimal.valueOf(1_000_000)), sum);
    }

    @Test
    @DisplayName("a zero price costs zero at ledger scale")
    void zeroPrice() {
        PriceEntry free = price("0", "0", "0");
        assertEquals(0, CostEngine.price(500, 0, 500, free).amountUsd().signum());
        assertEquals(8, CostEngine.zero().scale());
    }

    @Test
    @DisplayName("impossible counts and negative prices are refused")
    void invalidInputs() {
        PriceEntry p = price("0.001", "0.002", null);
        assertThrows(IllegalArgumentException.class, () -> CostEngine.price(-1, 0, 0, p));
        assertThrows(IllegalArgumentException.class, () -> CostEngine.price(10, 11, 0, p));
        assertThrows(IllegalArgumentException.class, () -> price("-0.001", "0.002", null));
    }
}

// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.comparison;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("Cross-provider comparison table (plan 11.9)")
class ComparisonReportTest {

    @Test
    @DisplayName("one row per model; a fake run is labelled as not a measurement; money printed as the ledger stored it")
    void render() {
        String table = ComparisonReport.render(List.of(
                new ComparisonReport.Summary("openai-gpt-4o-mini", "OPENAI", "openai-list-2024-07", false, 6, 6, 5,
                        300, 40, new BigDecimal("0.00006900"), 900, 1400, 850, 1300),
                new ComparisonReport.Summary("bedrock-nova-micro", "BEDROCK", "bedrock-list-2024-12", true, 6, 6, 0,
                        12000, 3000, new BigDecimal("0.00084000"), 20, 40, 5, 9)));

        List<String> lines = table.lines().toList();
        assertEquals(4, lines.size());
        assertTrue(lines.get(2).contains("| live |"));
        assertTrue(lines.get(2).contains("| 5/6 |"));
        assertTrue(lines.get(2).contains("0.00006900"), "BigDecimal as stored, no float formatting");
        assertTrue(lines.get(3).contains("fake (harness check, not a measurement)"));
        assertFalse(table.toLowerCase().contains("quality"));
    }

    @Test
    @DisplayName("the median is a value that occurred, never an interpolation")
    void median() {
        assertEquals(20, ComparisonReport.p50(List.of(40, 10, 20, 30)));
        assertEquals(7, ComparisonReport.p50(List.of(7)));
    }
}

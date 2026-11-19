// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.cache;

import com.explore.aigateway.core.invocation.TaskClass;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.math.BigDecimal;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 4.10 (ADR-5). Decision-bearing task classes are prohibited from the semantic cache in code:
 * a tenant that opts in to everything still cannot turn them on.
 */
@DisplayName("Semantic cache prohibition (plan 4.10, ADR-5)")
class SemanticCacheProhibitionTest {

    private static final SemanticCachePolicy EVERYTHING = new SemanticCachePolicy(
            Map.of("tenant-a", EnumSet.allOf(TaskClass.class)), new BigDecimal("0.95"), Map.of());

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = TaskClass.class, names = {"CLASSIFICATION", "EXTRACTION", "REASONING", "EMBEDDING"})
    @DisplayName("prohibited even when the tenant opted in")
    void decisionBearingClassesAreProhibited(TaskClass taskClass) {
        assertFalse(SemanticCachePolicy.permitted(taskClass));
        assertFalse(EVERYTHING.appliesTo("tenant-a", taskClass));
    }

    @Test
    @DisplayName("SUMMARY is the only permitted class, and only for a tenant that opted in")
    void onlySummaryAndOnlyOptedIn() {
        assertEquals(Set.of(TaskClass.SUMMARY), EnumSet.complementOf(EnumSet.copyOf(SemanticCachePolicy.PROHIBITED)));
        assertTrue(EVERYTHING.appliesTo("tenant-a", TaskClass.SUMMARY));
        assertFalse(EVERYTHING.appliesTo("tenant-b", TaskClass.SUMMARY), "off by default");
        assertFalse(SemanticCachePolicy.disabled().appliesTo("tenant-a", TaskClass.SUMMARY));
    }

    @Test
    @DisplayName("thresholds are per tenant, and a loose threshold is refused")
    void thresholds() {
        SemanticCachePolicy policy = new SemanticCachePolicy(Map.of(), new BigDecimal("0.95"),
                Map.of("tenant-a", new BigDecimal("0.98")));
        assertEquals(new BigDecimal("0.98"), policy.thresholdFor("tenant-a"));
        assertEquals(new BigDecimal("0.95"), policy.thresholdFor("tenant-b"));
        assertThrows(IllegalArgumentException.class,
                () -> new SemanticCachePolicy(Map.of(), new BigDecimal("0.5"), Map.of()));
    }
}

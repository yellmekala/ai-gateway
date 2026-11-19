// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.cost;

import com.explore.aigateway.core.catalogue.ModelDescriptor;
import com.explore.aigateway.core.catalogue.ModelLifecycle;
import com.explore.aigateway.core.invocation.ExecutionCertainty;
import com.explore.aigateway.core.invocation.UsageReport;
import com.explore.aigateway.core.invocation.UsageSource;
import com.explore.aigateway.core.pricing.PriceEntry;
import com.explore.aigateway.core.provider.Capability;
import com.explore.aigateway.core.provider.ProviderId;
import com.explore.aigateway.core.routing.RoutedModel;
import com.explore.aigateway.core.tokens.TokenEstimator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Plan 3.4: every number on a row says where it came from, and the price list stays attached. */
@DisplayName("Usage provenance (plan 3.4)")
class UsageProvenanceTest {

    private final TokenEstimator estimator = new TokenEstimator();

    private final RoutedModel routed = routed();

    private static RoutedModel routed() {
        ModelDescriptor m = new ModelDescriptor("m1", ProviderId.STUB, "m1", Set.of(Capability.CHAT), 8000, 1000,
                "global", ModelLifecycle.ACTIVE, false, "o200k_base");
        PriceEntry p = new PriceEntry(UUID.randomUUID(), "m1", "test-v2", "global", new BigDecimal("0.001"),
                new BigDecimal("0.002"), new BigDecimal("0.0005"), Instant.EPOCH);
        return new RoutedModel(m, p, 20, 100, CostEngine.price(20, 0, 100, p), "test");
    }

    @Test
    @DisplayName("reported usage is used as reported, cached tokens included, and priced")
    void providerReported() {
        UsageAttribution a = UsageAttribution.forOutcome(routed, ExecutionCertainty.EXECUTED,
                new UsageReport(30, 7, 10, UsageSource.PROVIDER_REPORTED), "ignored", estimator);

        assertEquals(UsageSource.PROVIDER_REPORTED, a.source());
        assertEquals(30, a.inputTokens());
        assertEquals(10, a.cachedInputTokens());
        assertEquals(CostEngine.price(30, 10, 7, routed.price()).amountUsd(), a.actualCostUsd());
        assertEquals(routed.estimatedCost().amountUsd(), a.estimatedCostUsd(), "the estimate is kept alongside");
        assertEquals("test-v2", a.pricingVersion());
        assertEquals("global", a.region());
    }

    @Test
    @DisplayName("no usage reported: estimated counts, labelled ESTIMATED, still priced, provenance kept")
    void estimatedWhenAbsent() {
        UsageAttribution a = UsageAttribution.forOutcome(routed, ExecutionCertainty.EXECUTED, null,
                "three output words", estimator);

        assertEquals(UsageSource.ESTIMATED, a.source());
        assertEquals(20, a.inputTokens(), "the pre-call input estimate");
        assertEquals(estimator.count("three output words", "o200k_base"), a.outputTokens());
        assertEquals("test-v2", a.pricingVersion());
        assertEquals(UsageSource.ESTIMATED, a.asReport().source(), "the caller sees the label too");
    }

    @Test
    @DisplayName("executed with no text and no usage: priced at the output ceiling, labelled ESTIMATED")
    void ceilingWhenNothingToCount() {
        UsageAttribution a = UsageAttribution.forOutcome(routed, ExecutionCertainty.EXECUTED, null, null, estimator);
        assertEquals(100, a.outputTokens());
        assertEquals(routed.estimatedCost().amountUsd(), a.actualCostUsd());
    }

    @Test
    @DisplayName("not executed: zero actual cost, no tokens")
    void notExecuted() {
        UsageAttribution a = UsageAttribution.forOutcome(routed, ExecutionCertainty.NOT_EXECUTED, null, null, estimator);
        assertEquals(0, a.actualCostUsd().signum());
        assertNull(a.inputTokens());
        assertEquals("test-v2", a.pricingVersion());
    }

    @Test
    @DisplayName("unknown: actual cost is null, not zero, and the estimate records the exposure")
    void unknown() {
        UsageAttribution a = UsageAttribution.forOutcome(routed, ExecutionCertainty.UNKNOWN, null, null, estimator);
        assertNull(a.actualCostUsd(), "null means not known; zero would claim nothing was charged");
        assertEquals(routed.estimatedCost().amountUsd(), a.estimatedCostUsd());
        assertNull(a.asReport());
    }
}

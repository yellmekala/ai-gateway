// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.comparison;

import java.math.BigDecimal;
import java.util.List;

/**
 * Plan 11.9: the cross-provider table. One {@link Summary} per model, built from that run's ledger rows only.
 * <p>
 * What the table says and does not say: the property pass rate is deterministic substring checks on a fixed question
 * set, not a judgement of answer quality; latency and cost are this run's ledger figures on this machine and network,
 * at the catalogue's list prices. A run against a fake provider is marked as such and is a check of the harness, not a
 * measurement.
 */
public final class ComparisonReport {

    public record Summary(String modelKey, String provider, String pricingVersion, boolean fake, int calls,
                          int okRows, int propertyPassed, long inputTokens, long outputTokens, BigDecimal actualCostUsd,
                          int gatewayP50Ms, int gatewayMaxMs, int providerP50Ms, int providerMaxMs) {
    }

    private ComparisonReport() {
    }

    public static String render(List<Summary> summaries) {
        StringBuilder out = new StringBuilder();
        out.append("| model | provider | source | calls | OK rows | property pass | in tokens | out tokens | ")
                .append("actual USD | gateway ms p50 / max | provider ms p50 / max | pricing version |\n")
                .append("|---|---|---|---|---|---|---|---|---|---|---|---|\n");
        for (Summary s : summaries) {
            out.append("| ").append(s.modelKey())
                    .append(" | ").append(s.provider())
                    .append(" | ").append(s.fake() ? "**fake (harness check, not a measurement)**" : "live")
                    .append(" | ").append(s.calls())
                    .append(" | ").append(s.okRows())
                    .append(" | ").append(s.propertyPassed()).append("/").append(s.calls())
                    .append(" | ").append(s.inputTokens())
                    .append(" | ").append(s.outputTokens())
                    .append(" | ").append(s.actualCostUsd().toPlainString())
                    .append(" | ").append(s.gatewayP50Ms()).append(" / ").append(s.gatewayMaxMs())
                    .append(" | ").append(s.providerP50Ms()).append(" / ").append(s.providerMaxMs())
                    .append(" | ").append(s.pricingVersion())
                    .append(" |\n");
        }
        return out.toString();
    }

    /** Median of a non-empty list, lower middle for an even count: no interpolation, every value is a real row. */
    static int p50(List<Integer> values) {
        List<Integer> sorted = values.stream().sorted().toList();
        return sorted.get((sorted.size() - 1) / 2);
    }
}

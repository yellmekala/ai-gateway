// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.cost;

import com.explore.aigateway.core.invocation.ExecutionCertainty;
import com.explore.aigateway.core.invocation.UsageReport;
import com.explore.aigateway.core.invocation.UsageSource;
import com.explore.aigateway.core.routing.RoutedModel;
import com.explore.aigateway.core.tokens.TokenEstimator;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * The usage and cost columns of one ledger row, and where each number came from.
 * <p>
 * The rules, one per execution certainty:
 * <ul>
 *   <li><b>EXECUTED, provider reported usage</b>: those counts, {@code PROVIDER_REPORTED}, priced.</li>
 *   <li><b>EXECUTED, no usage reported</b>: the pre-call input estimate and a count of the returned
 *       text (or the output ceiling if there is no text), labelled {@code ESTIMATED}, priced. The label
 *       stays on the row for good, so nobody later mistakes the number for what the provider billed.</li>
 *   <li><b>NOT_EXECUTED</b>: no tokens, actual cost zero. Nothing ran, so nothing is owed.</li>
 *   <li><b>UNKNOWN</b>: no tokens, actual cost <em>null</em>. Null means "not known", which is the
 *       truth; the estimate stays on the row as the exposure the reconciler has to resolve.</li>
 * </ul>
 * Whenever a model was chosen, its pricing version and region are kept, whatever the outcome.
 */
public record UsageAttribution(Integer inputTokens,
                               Integer outputTokens,
                               Integer cachedInputTokens,
                               UsageSource source,
                               BigDecimal estimatedCostUsd,
                               BigDecimal actualCostUsd,
                               String pricingVersion,
                               String region) {

    public UsageAttribution {
        Objects.requireNonNull(source, "source");
    }

    /** No model was chosen and nothing ran: a replay, or a call no model could take. */
    public static UsageAttribution notCharged() {
        return new UsageAttribution(null, null, null, UsageSource.ESTIMATED, null, CostEngine.zero(), null, null);
    }

    /**
     * Nothing was charged, but a model was chosen, so the row still says which price list was in force:
     * a cache hit answered as that model, and its zero cost is zero under that version. No estimate is
     * recorded; an estimate here would read as spend that never happened.
     */
    public static UsageAttribution notChargedAt(String pricingVersion, String region) {
        return new UsageAttribution(null, null, null, UsageSource.ESTIMATED, null, CostEngine.zero(), pricingVersion,
                region);
    }

    public static UsageAttribution forOutcome(RoutedModel routed, ExecutionCertainty certainty,
                                              UsageReport reported, String outputText, TokenEstimator estimator) {
        Objects.requireNonNull(routed, "routed");
        Objects.requireNonNull(certainty, "certainty");
        BigDecimal estimate = routed.estimatedCost().amountUsd();
        String version = routed.price().pricingVersion();
        String region = routed.price().region();
        return switch (certainty) {
            case NOT_EXECUTED -> new UsageAttribution(null, null, null, UsageSource.ESTIMATED, estimate,
                    CostEngine.zero(), version, region);
            case UNKNOWN -> new UsageAttribution(null, null, null, UsageSource.ESTIMATED, estimate,
                    null, version, region);
            case EXECUTED -> {
                UsageReport usage = reported != null ? reported : estimated(routed, outputText, estimator);
                Cost actual = CostEngine.price(usage.inputTokens(), usage.cachedInputTokens(), usage.outputTokens(),
                        routed.price());
                yield new UsageAttribution(usage.inputTokens(), usage.outputTokens(), usage.cachedInputTokens(),
                        usage.source(), estimate, actual.amountUsd(), version, region);
            }
        };
    }

    /** The counts as a report, for the caller's response; null when the row carries none. */
    public UsageReport asReport() {
        if (inputTokens == null || outputTokens == null) {
            return null;
        }
        return new UsageReport(inputTokens, outputTokens, cachedInputTokens == null ? 0 : cachedInputTokens, source);
    }

    private static UsageReport estimated(RoutedModel routed, String outputText, TokenEstimator estimator) {
        int output = outputText == null
                ? routed.outputCeiling()
                : estimator.count(outputText, routed.model().tokenEncoding());
        return new UsageReport(routed.estimatedInputTokens(), output, 0, UsageSource.ESTIMATED);
    }
}

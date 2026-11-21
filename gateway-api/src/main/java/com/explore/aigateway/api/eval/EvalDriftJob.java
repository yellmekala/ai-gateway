// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.eval;

import com.explore.aigateway.api.error.GatewayException;
import com.explore.aigateway.api.invocation.InvocationCommand;
import com.explore.aigateway.api.invocation.InvocationResult;
import com.explore.aigateway.api.invocation.InvocationService;
import com.explore.aigateway.api.prompt.PromptRegistryService;
import com.explore.aigateway.core.eval.AssertionEvaluator;
import com.explore.aigateway.core.eval.AssertionResult;
import com.explore.aigateway.core.eval.DriftCheck;
import com.explore.aigateway.core.eval.EvalCase;
import com.explore.aigateway.core.eval.EvalScoring;
import com.explore.aigateway.core.ledger.LedgerStore;
import com.explore.aigateway.core.prompt.PromptAuthoringPolicy;
import com.explore.aigateway.core.prompt.PromptStore;
import com.explore.aigateway.core.prompt.PromptVersion;
import com.explore.aigateway.core.tenant.TenantContext;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ResourceLoader;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Re-runs a frozen baseline and compares the result with what was recorded when it was frozen (D1.2.4).
 * <p>
 * The cases go through {@link InvocationService} as evaluation calls of a registered prompt version, under the
 * drift tenant: governed like any call (screened, budgeted, one ledger row each) and never served from a cache,
 * because a cached answer is not a measurement. Outputs are held in memory for the assertion only.
 * <p>
 * Metrics (no tenant label; {@code baseline} is the baseline id from the repo file, a handful of values at most):
 * {@code gateway_eval_drift_breached} 1/0, {@code gateway_eval_drift_score_delta_pct},
 * {@code gateway_eval_drift_newly_failing_cases}, {@code gateway_eval_drift_last_success_timestamp_seconds}, and
 * {@code gateway_eval_drift_runs_total{outcome}}. A run that could not finish (provider down, budget) is
 * {@code incomplete} and leaves the last result in place; staleness is its own alert.
 */
@Component
public class EvalDriftJob {

    private static final Logger log = LoggerFactory.getLogger(EvalDriftJob.class);

    /** The outcome of one run; {@code report} is null when the run did not complete. */
    public record Run(String outcome, DriftCheck.Report report) {
    }

    private final DriftProperties properties;
    private final ResourceLoader resources;
    private final InvocationService invocations;
    private final PromptRegistryService registry;
    private final PromptStore prompts;
    private final LedgerStore ledger;
    private final BigDecimal thresholdPct;
    private final MeterRegistry meters;
    private final Clock clock;
    private final AtomicReference<DriftCheck.Report> last = new AtomicReference<>();
    private final AtomicReference<Double> lastSuccessEpoch = new AtomicReference<>(Double.NaN);
    private volatile String gaugesFor;

    public EvalDriftJob(DriftProperties properties, ResourceLoader resources, InvocationService invocations,
                        PromptRegistryService registry, PromptStore prompts, LedgerStore ledger,
                        com.explore.aigateway.api.config.GatewayProperties gatewayProperties, MeterRegistry meters,
                        Clock clock) {
        this.properties = properties;
        this.resources = resources;
        this.invocations = invocations;
        this.registry = registry;
        this.prompts = prompts;
        this.ledger = ledger;
        this.thresholdPct = gatewayProperties.eval().thresholdPct();
        this.meters = meters;
        this.clock = clock;
    }

    @Scheduled(cron = "${gateway.eval.drift.cron:0 0 3 * * *}", zone = "UTC")
    public void scheduled() {
        if (properties.enabled()) {
            run(properties.baselineLocation());
        }
    }

    /** One run against the baseline at {@code location}. Public so CI (and an operator script) can run it directly. */
    public Run run(String location) {
        DriftBaselineFile file;
        try {
            file = load(location);
        } catch (IOException | RuntimeException e) {
            log.warn("Drift baseline {} could not be read: {}", location, e.getClass().getSimpleName());
            count("unknown", "baseline_unreadable");
            return new Run("baseline_unreadable", null);
        }
        registerGauges(file.baselineId());
        TenantContext drift = new TenantContext(properties.tenantId(), properties.subject(),
                Set.of(PromptAuthoringPolicy.ROLE_ADMIN));
        PromptVersion version = versionFor(drift, file);
        if (!version.checksum().equals(file.promptChecksum())) {
            log.warn("Drift baseline {}: prompt checksum {} does not match the baseline's {}; refresh the baseline",
                    file.baselineId(), version.checksum(), file.promptChecksum());
            count(file.baselineId(), "baseline_mismatch");
            return new Run("baseline_mismatch", null);
        }

        UUID runId = UUID.randomUUID();
        List<EvalScoring.CaseOutcome> outcomes = new ArrayList<>();
        for (EvalCase c : file.cases()) {
            AssertionResult result;
            try {
                InvocationResult answer = invocations.invoke(drift, "drift-" + runId + "-" + c.caseKey(),
                        InvocationCommand.forEvaluation(file.taskClass(), file.promptId(), version.version(),
                                c.variables()));
                ledger.findById(drift.tenantId(), answer.invocationId())
                        .filter(row -> !file.model().equals(row.modelKey()))
                        .ifPresent(row -> log.warn("Drift baseline {}: case {} ran on {}, the baseline on {}",
                                file.baselineId(), c.caseKey(), row.modelKey(), file.model()));
                result = AssertionEvaluator.evaluate(c.assertion(), answer.output());
            } catch (GatewayException e) {
                if ("RISK_BLOCKED".equals(e.code())) {
                    result = AssertionResult.fail("CALL_RISK_BLOCKED");
                } else {
                    log.warn("Drift run {} incomplete at case {}: {}", runId, c.caseKey(), e.code());
                    count(file.baselineId(), "incomplete");
                    return new Run("incomplete", null);
                }
            }
            outcomes.add(new EvalScoring.CaseOutcome(c.caseKey(), c.assertion().type(), c.weight(), result.passed(),
                    result.reason()));
        }
        EvalScoring.Summary summary = EvalScoring.score(outcomes, thresholdPct);
        DriftCheck.Report report = DriftCheck.compare(file.baseline(), outcomes, summary.scorePct());
        last.set(report);
        lastSuccessEpoch.set(clock.instant().toEpochMilli() / 1000.0);
        String outcome = report.breached() ? "breached" : "ok";
        count(file.baselineId(), outcome);
        log.info("Drift run {} on {}: score {} (baseline {}), newly failing {}, breached {}", runId,
                file.baselineId(), report.currentScorePct(), report.baselineScorePct(), report.newlyFailing(),
                report.breached());
        return new Run(outcome, report);
    }

    private DriftBaselineFile load(String location) throws IOException {
        if (location == null || location.isBlank()) {
            throw new IllegalStateException("gateway.eval.drift.baseline-location is not set");
        }
        try (InputStream in = resources.getResource(location).getInputStream()) {
            return DriftBaselineFile.read(in);
        }
    }

    /** The registered version whose content equals the baseline prompt, registering it the first time. */
    private PromptVersion versionFor(TenantContext drift, DriftBaselineFile file) {
        return prompts.listVersions(drift.tenantId(), file.promptId()).stream()
                .filter(v -> v.checksum().equals(file.prompt().checksum()))
                .findFirst()
                .orElseGet(() -> registry.register(drift, file.prompt()));
    }

    private void count(String baseline, String outcome) {
        Counter.builder("gateway.eval.drift.runs").description("Drift runs against a frozen baseline")
                .tag("baseline", baseline).tag("outcome", outcome).register(meters).increment();
    }

    private synchronized void registerGauges(String baseline) {
        if (baseline.equals(gaugesFor)) {
            return;
        }
        gaugesFor = baseline;
        Gauge.builder("gateway.eval.drift.breached", last, r -> r.get() == null ? Double.NaN
                        : r.get().breached() ? 1 : 0)
                .description("1 when the last completed drift run breached its baseline thresholds")
                .tag("baseline", baseline).register(meters);
        Gauge.builder("gateway.eval.drift.score.delta.pct", last, r -> r.get() == null ? Double.NaN
                        : r.get().scoreDeltaPct().doubleValue())
                .description("Current score minus baseline score, percentage points")
                .tag("baseline", baseline).register(meters);
        Gauge.builder("gateway.eval.drift.newly.failing.cases", last, r -> r.get() == null ? Double.NaN
                        : r.get().newlyFailing().size())
                .description("Cases that passed in the baseline and fail now")
                .tag("baseline", baseline).register(meters);
        Gauge.builder("gateway.eval.drift.last.success.timestamp.seconds", lastSuccessEpoch, AtomicReference::get)
                .description("When the last drift run completed")
                .tag("baseline", baseline).register(meters);
    }
}

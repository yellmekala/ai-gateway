// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.telemetry;

import com.explore.aigateway.api.ledger.LedgerCommitListener;
import com.explore.aigateway.core.cache.CacheTier;
import com.explore.aigateway.core.invocation.InvocationStatus;
import com.explore.aigateway.core.ledger.LedgerEntry;
import com.explore.aigateway.core.provider.ProviderId;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.Timer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.EnumSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Invocation metrics, recorded from the committed ledger row ({@code ObservedLedgerStore}). Every terminal path
 * writes exactly one row, so every invocation is counted once, whichever path it took, and a call that rolled back
 * is not counted at all. The counters can be checked against the ledger ({@code MetricLedgerAgreementIT}).
 * <p>
 * <strong>Labels: {@code provider}, {@code model}, {@code status}, {@code task_class}, and on the invocation counter
 * {@code sensitivity} (an enum). Nothing else.</strong> Never a
 * tenant, a subject, a request or correlation id, a prompt id or any text: per-tenant detail is in the ledger and the
 * rollups, read on demand (TDD section 10). Provider, status and task class are enums. The model comes from the
 * catalogue and passes through a {@link BoundedLabel}, so its cardinality has a ceiling whatever the catalogue holds.
 * {@code MetricCardinalityTest} and {@code MetricCardinalityIT} are release-blocking.
 * <p>
 * Two cache meters use a {@code tier} label instead, an enum. Cost is deliberately not a metric: a meter is a
 * double, and money is never a double here. Cost per tenant per model is read from the rollups.
 */
@Component
public class InvocationMetrics implements LedgerCommitListener, StreamTimings {

    public static final String INVOCATIONS = "gateway.invocations";
    public static final String DURATION = "gateway.invocation.duration";
    public static final String PROVIDER_DURATION = "gateway.provider.duration";
    public static final String INPUT_TOKENS = "gateway.tokens.input";
    public static final String OUTPUT_TOKENS = "gateway.tokens.output";
    public static final String CACHE_HITS = "gateway.cache.hits";
    public static final String CACHE_DEGRADED = "gateway.cache.degraded";
    /** Plan 13.1: provider send to the first content chunk of a stream. Labels {@code model}, {@code outcome}. */
    public static final String STREAM_FIRST_TOKEN = "gateway.stream.first_token";
    /** Plan 13.1: provider send to the terminal of a stream. Labels {@code model}, {@code outcome}. */
    public static final String STREAM_DURATION = "gateway.stream.duration";
    /**
     * D1.3.1: tool calls the model asked for on agent steps, counted from the ledger row's call count. Labels
     * {@code model} and {@code outcome} (the row's status). Never a tool name, an argument, a run id or a tenant.
     */
    public static final String TOOL_CALLS = "gateway.agent.tool_calls";

    /** The label value when no model or provider was involved: a risk block, no eligible model. */
    public static final String NONE = "none";
    /** At most this many distinct model labels; later ones are reported as {@value BoundedLabel#OTHER}. */
    public static final int MAX_MODELS = 20;

    /** Histogram buckets for both timers: from a cache hit to the call deadline. */
    static final Duration[] BUCKETS = {
            Duration.ofMillis(25), Duration.ofMillis(50), Duration.ofMillis(100), Duration.ofMillis(250),
            Duration.ofMillis(500), Duration.ofSeconds(1), Duration.ofMillis(2500), Duration.ofSeconds(5),
            Duration.ofSeconds(10), Duration.ofSeconds(30), Duration.ofSeconds(60)};

    private static final Set<InvocationStatus> CACHE_HIT = EnumSet.of(InvocationStatus.CACHE_HIT_EXACT,
            InvocationStatus.CACHE_HIT_SEMANTIC);

    private final MeterRegistry meters;
    private final BoundedLabel models;

    @Autowired
    public InvocationMetrics(MeterRegistry meters) {
        this(meters, MAX_MODELS);
    }

    InvocationMetrics(MeterRegistry meters, int maxModels) {
        this.meters = meters;
        this.models = new BoundedLabel(maxModels, Pattern.compile("[a-z0-9][a-z0-9._-]{0,63}"));
    }

    @Override
    public void committed(LedgerEntry row) {
        String provider = provider(row.provider());
        String model = row.modelKey() == null ? NONE : models.valueOf(row.modelKey());
        String taskClass = row.taskClass().name();
        Tags tags = Tags.of("provider", provider, "model", model, "status", row.status().name(),
                "task_class", taskClass);

        // 13.2: the invocation counter also carries the sensitivity level, three enum values and "none" for a row
        // written before the request was classified. The level, never what was detected.
        meters.counter(INVOCATIONS, tags.and("sensitivity",
                row.dataSensitivity() == null ? NONE : row.dataSensitivity().name())).increment();
        timer(DURATION, "Gateway time for one governed invocation, from admission to the ledger row", tags)
                .record(row.gatewayLatencyMs(), TimeUnit.MILLISECONDS);
        if (row.providerLatencyMs() != null) {
            timer(PROVIDER_DURATION, "Provider time for the attempt whose result was recorded", tags)
                    .record(row.providerLatencyMs(), TimeUnit.MILLISECONDS);
        }

        Tags usage = Tags.of("provider", provider, "model", model, "task_class", taskClass);
        if (row.inputTokens() != null && row.inputTokens() > 0) {
            meters.counter(INPUT_TOKENS, usage).increment(row.inputTokens());
        }
        if (row.outputTokens() != null && row.outputTokens() > 0) {
            meters.counter(OUTPUT_TOKENS, usage).increment(row.outputTokens());
        }

        CacheTier tier = tier(row.cacheTier());
        if (tier == CacheTier.DEGRADED) {
            meters.counter(CACHE_DEGRADED, "task_class", taskClass).increment();
        } else if (tier != null && CACHE_HIT.contains(row.status())) {
            meters.counter(CACHE_HITS, "tier", tier.name()).increment();
        }
        if (row.toolActivity() != null && row.toolActivity().callCount() > 0) {
            meters.counter(TOOL_CALLS, "model", model, "outcome", row.status().name())
                    .increment(row.toolActivity().callCount());
        }
    }

    /**
     * Plan 13.1. Two labels only: {@code model} (catalogue id, bounded like every model label) and {@code outcome}
     * (the row's status, an enum). A stream that never produced a token records its duration and no first-token
     * sample. Same buckets as the invocation timers; no figure is published from these until measured (13.3).
     */
    @Override
    public void streamEnded(String modelKey, InvocationStatus outcome, Integer firstTokenMs, int durationMs) {
        Tags tags = Tags.of("model", modelKey == null ? NONE : models.valueOf(modelKey), "outcome", outcome.name());
        if (firstTokenMs != null) {
            timer(STREAM_FIRST_TOKEN, "Stream time from provider send to the first content chunk", tags)
                    .record(firstTokenMs, TimeUnit.MILLISECONDS);
        }
        timer(STREAM_DURATION, "Stream time from provider send to its terminal", tags)
                .record(Math.max(0, durationMs), TimeUnit.MILLISECONDS);
    }

    private Timer timer(String name, String description, Tags tags) {
        return Timer.builder(name).description(description).tags(tags).serviceLevelObjectives(BUCKETS)
                .register(meters);
    }

    private static String provider(String raw) {
        if (raw == null) {
            return NONE;
        }
        for (ProviderId id : ProviderId.values()) {
            if (id.name().equals(raw)) {
                return raw;
            }
        }
        return BoundedLabel.OTHER;
    }

    private static CacheTier tier(String raw) {
        if (raw == null) {
            return null;
        }
        for (CacheTier tier : CacheTier.values()) {
            if (tier.name().equals(raw)) {
                return tier;
            }
        }
        return null;
    }
}

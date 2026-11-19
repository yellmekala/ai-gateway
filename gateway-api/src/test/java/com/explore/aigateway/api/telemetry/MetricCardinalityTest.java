// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.telemetry;

import com.explore.aigateway.core.invocation.ExecutionCertainty;
import com.explore.aigateway.core.invocation.InvocationStatus;
import com.explore.aigateway.core.invocation.TaskClass;
import com.explore.aigateway.core.invocation.UsageSource;
import com.explore.aigateway.core.ledger.LedgerEntry;
import com.explore.aigateway.core.ledger.RetentionClass;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * RELEASE-BLOCKING (Phase 10.1). The invocation metrics have a fixed set of label names and a ceiling on every
 * label's values, so the number of series cannot grow with tenants, requests, prompts or models.
 * <p>
 * Method: drive the metrics with thousands of ledger rows whose tenant, subject, correlation id, idempotency key and
 * prompt id are all unique, and whose model names run far past the ceiling. Then read every meter the registry holds.
 */
@DisplayName("Metric cardinality is bounded by construction (10.1, release-blocking)")
class MetricCardinalityTest {

    private static final Set<String> ALLOWED_LABELS = Set.of("provider", "model", "status", "task_class", "tier",
            "outcome", "sensitivity");
    private static final List<String> FORBIDDEN_LABELS = List.of("tenant", "tenantid", "tenant_id", "subject", "user",
            "correlation_id", "correlationid", "request_id", "requestid", "idempotency_key", "prompt", "prompt_id",
            "promptid", "invocation_id", "id");

    private static LedgerEntry row(String tenant, String model, String provider, InvocationStatus status,
                                   TaskClass task, String tier, Integer in, Integer out) {
        return new LedgerEntry(UUID.randomUUID(), tenant, "subject-" + tenant, UUID.randomUUID(), "key-" + tenant, task,
                status, model, provider, "test", false, "prompt-" + tenant, 1, "a".repeat(64), "p1", in, out, 0,
                UsageSource.PROVIDER_REPORTED, new BigDecimal("0.00001"), new BigDecimal("0.00001"), "pv-1", "eu",
                12, 7, tier, ExecutionCertainty.EXECUTED, null, RetentionClass.STANDARD, Instant.now());
    }

    @Test
    @DisplayName("ten thousand tenants produce the same series as one")
    void tenantsDoNotMultiplySeries() {
        MeterRegistry one = new SimpleMeterRegistry();
        InvocationMetrics single = new InvocationMetrics(one);
        single.committed(row("tenant-0", "stub-echo", "STUB", InvocationStatus.OK, TaskClass.SUMMARY, null, 10, 5));

        MeterRegistry many = new SimpleMeterRegistry();
        InvocationMetrics crowd = new InvocationMetrics(many);
        for (int i = 0; i < 10_000; i++) {
            crowd.committed(row("tenant-" + i, "stub-echo", "STUB", InvocationStatus.OK, TaskClass.SUMMARY, null, 10, 5));
        }

        assertEquals(one.getMeters().size(), many.getMeters().size(),
                "the meter count must not depend on how many tenants called");
        assertEquals(10_000.0, many.get(InvocationMetrics.INVOCATIONS).counter().count(), 0.0,
                "yet every call is counted");
    }

    @Test
    @DisplayName("model names past the ceiling collapse into one 'other' series, and odd names never become labels")
    void modelLabelIsCapped() {
        MeterRegistry registry = new SimpleMeterRegistry();
        InvocationMetrics metrics = new InvocationMetrics(registry, 3);
        for (int i = 0; i < 50; i++) {
            metrics.committed(row("t", "model-" + i, "STUB", InvocationStatus.OK, TaskClass.SUMMARY, null, 1, 1));
        }
        metrics.committed(row("t", "Has Spaces And CAPS", "STUB", InvocationStatus.OK, TaskClass.SUMMARY, null, 1, 1));
        metrics.committed(row("t", "tenant-a/secret-prompt-text", "STUB", InvocationStatus.OK, TaskClass.SUMMARY, null, 1, 1));

        Set<String> models = new HashSet<>();
        registry.find(InvocationMetrics.INVOCATIONS).counters()
                .forEach(c -> models.add(c.getId().getTag("model")));
        assertTrue(models.size() <= 4, "at most the ceiling plus 'other', saw " + models);
        assertTrue(models.contains(BoundedLabel.OTHER));
        assertFalse(models.contains("Has Spaces And CAPS"));
        assertFalse(models.contains("tenant-a/secret-prompt-text"));
    }

    @Test
    @DisplayName("every meter uses only the allowed label names, with value shapes that cannot hold free text")
    void labelNamesAreFixed() {
        MeterRegistry registry = new SimpleMeterRegistry();
        InvocationMetrics metrics = new InvocationMetrics(registry);
        for (InvocationStatus status : InvocationStatus.values()) {
            for (TaskClass task : TaskClass.values()) {
                metrics.committed(row("tenant-x", "stub-echo", "STUB", status, task, status == InvocationStatus.CACHE_HIT_EXACT
                        ? "L1" : null, 3, 4));
            }
        }
        metrics.committed(row("tenant-x", "stub-echo", "STUB", InvocationStatus.CACHE_DEGRADED, TaskClass.SUMMARY,
                "DEGRADED", 3, 4));
        metrics.committed(row("tenant-x", "stub-echo", "no-such-provider", InvocationStatus.OK, TaskClass.SUMMARY, null, 3, 4));

        for (Meter meter : registry.getMeters()) {
            assertTrue(meter.getId().getName().startsWith("gateway."), "unexpected meter " + meter.getId().getName());
            for (Tag tag : meter.getId().getTags()) {
                // A registry that keeps histogram buckets as meters adds the bucket bound, "le": a fixed set (the SLO list).
                boolean bucketBound = tag.getKey().equals("le") && meter.getId().getName().endsWith(".histogram");
                assertTrue(bucketBound || ALLOWED_LABELS.contains(tag.getKey()),
                        meter.getId().getName() + " has a label that is not on the allow-list: " + tag.getKey());
                assertFalse(FORBIDDEN_LABELS.contains(tag.getKey().toLowerCase()), "forbidden label " + tag.getKey());
                assertTrue(tag.getValue().matches("[A-Za-z0-9._-]{1,64}"),
                        "a label value that could carry text: " + tag.getValue());
                assertFalse(tag.getValue().contains("tenant"), "a label value carries a tenant id");
            }
        }
        Set<String> providers = new HashSet<>();
        registry.find(InvocationMetrics.INVOCATIONS).counters().forEach(c -> providers.add(c.getId().getTag("provider")));
        assertTrue(providers.contains(BoundedLabel.OTHER), "an unknown provider is reported as other");
        assertFalse(providers.contains("no-such-provider"));
    }

    @Test
    @DisplayName("a call that used no model or provider is labelled 'none', and money is never a meter")
    void noModelAndNoMoney() {
        MeterRegistry registry = new SimpleMeterRegistry();
        InvocationMetrics metrics = new InvocationMetrics(registry);
        metrics.committed(row("t", null, null, InvocationStatus.RISK_BLOCKED, TaskClass.SUMMARY, null, null, null));

        var counter = registry.get(InvocationMetrics.INVOCATIONS).counter();
        assertEquals(InvocationMetrics.NONE, counter.getId().getTag("model"));
        assertEquals(InvocationMetrics.NONE, counter.getId().getTag("provider"));
        for (Meter meter : registry.getMeters()) {
            String name = meter.getId().getName().toLowerCase();
            assertFalse(name.contains("cost") || name.contains("usd") || name.contains("money"),
                    "a cost meter exists: " + name);
        }
    }

    @Test
    @DisplayName("stream timers (13.1): labels model and outcome only, models capped, a thousand tenants add no series")
    void streamTimersAreBounded() {
        MeterRegistry registry = new SimpleMeterRegistry();
        InvocationMetrics metrics = new InvocationMetrics(registry, 3);
        for (int i = 0; i < 1_000; i++) {
            for (InvocationStatus status : InvocationStatus.values()) {
                metrics.streamEnded("model-" + (i % 50), status, i % 2 == 0 ? 120 : null, 900);
            }
        }
        metrics.streamEnded("tenant-a/secret-prompt-text", InvocationStatus.OK, 5, 10);
        metrics.streamEnded(null, InvocationStatus.NOT_SENT, null, 0);

        Set<String> models = new HashSet<>();
        for (String name : List.of(InvocationMetrics.STREAM_FIRST_TOKEN, InvocationMetrics.STREAM_DURATION)) {
            for (Meter meter : registry.find(name).meters()) {
                Set<String> keys = new HashSet<>();
                meter.getId().getTags().forEach(t -> keys.add(t.getKey()));
                assertEquals(Set.of("model", "outcome"), keys, name + " has labels " + keys);
                models.add(meter.getId().getTag("model"));
                assertTrue(InvocationStatus.valueOf(meter.getId().getTag("outcome")) != null);
            }
        }
        assertTrue(models.size() <= 5, "at most the ceiling, 'other' and 'none', saw " + models);
        assertFalse(models.contains("tenant-a/secret-prompt-text"));
        int series = registry.find(InvocationMetrics.STREAM_DURATION).timers().size();
        assertTrue(series <= 5 * InvocationStatus.values().length, "series bounded by models x outcomes: " + series);
    }

    @Test
    @DisplayName("the shared label type rejects a value that does not match its shape, and never exceeds its maximum")
    void boundedLabel() {
        BoundedLabel label = new BoundedLabel(2, java.util.regex.Pattern.compile("[a-z]{1,8}"));
        assertEquals("a", label.valueOf("a"));
        assertEquals("a", label.valueOf("a"));
        assertEquals("b", label.valueOf("b"));
        assertEquals(BoundedLabel.OTHER, label.valueOf("c"), "third distinct value is past the ceiling");
        assertEquals("a", label.valueOf("a"), "an admitted value stays admitted");
        assertEquals(BoundedLabel.OTHER, label.valueOf("UPPER"));
        assertEquals(BoundedLabel.OTHER, label.valueOf(null));
        assertEquals(BoundedLabel.OTHER, label.valueOf("two words"));
    }
}

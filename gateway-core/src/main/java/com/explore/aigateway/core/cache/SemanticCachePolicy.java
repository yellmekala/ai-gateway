// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.cache;

import com.explore.aigateway.core.invocation.TaskClass;

import java.math.BigDecimal;
import java.util.EnumSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Who may use the semantic cache (ADR-5). Off by default; a tenant opts in per task class; and some
 * task classes are prohibited here, in code, where no configuration can turn them back on.
 * <p>
 * Similarity is not identity. A summary tolerates approximate reuse. A classification, an extraction
 * or a reasoning result is a decision or a value: two similar inputs can need different answers, and
 * a reused answer would be silently wrong. Only {@link TaskClass#SUMMARY} is permitted. An agent tool step
 * (D1.3.1) is prohibited too: its answer is a decision about which tool to run next, made on tool results that
 * change from one run to the next.
 * <p>
 * Even for a summary, similarity gets one kind of request wrong systematically: text that differs only
 * in an identifier, an amount or a date. Embeddings weigh wording over identity, so "unmatched
 * settlements for merchant X in May" sits closer to the same sentence about April than to its own
 * paraphrase. {@code docs/HNSW_SWEEP.md} measures it on 500 queries. The invocation flow therefore
 * never consults this cache for a registry prompt, whatever a tenant configured, and a tenant should
 * opt in only for free-text questions that carry no identifiers.
 */
public final class SemanticCachePolicy {

    /** Prohibited whatever a tenant configures. Exposed so the prohibition test reads the real list. */
    public static final Set<TaskClass> PROHIBITED = EnumSet.of(
            TaskClass.CLASSIFICATION, TaskClass.EXTRACTION, TaskClass.REASONING, TaskClass.EMBEDDING,
            TaskClass.AGENT_TOOL_STEP);

    private final Map<String, Set<TaskClass>> optIns;
    private final BigDecimal defaultThreshold;
    private final Map<String, BigDecimal> thresholds;

    /**
     * @param optIns     tenant to the task classes it opted in for
     * @param thresholds per-tenant similarity thresholds; there is no single global risk appetite
     */
    public SemanticCachePolicy(Map<String, Set<TaskClass>> optIns, BigDecimal defaultThreshold,
                               Map<String, BigDecimal> thresholds) {
        this.optIns = Map.copyOf(Objects.requireNonNull(optIns, "optIns"));
        this.defaultThreshold = Objects.requireNonNull(defaultThreshold, "defaultThreshold");
        this.thresholds = Map.copyOf(Objects.requireNonNull(thresholds, "thresholds"));
        if (defaultThreshold.compareTo(new BigDecimal("0.80")) < 0 || defaultThreshold.compareTo(BigDecimal.ONE) > 0) {
            throw new IllegalArgumentException("a similarity threshold below 0.80 is not a cache, it is a guess");
        }
    }

    public static SemanticCachePolicy disabled() {
        return new SemanticCachePolicy(Map.of(), new BigDecimal("0.95"), Map.of());
    }

    public static boolean permitted(TaskClass taskClass) {
        return !PROHIBITED.contains(taskClass);
    }

    public boolean appliesTo(String tenantId, TaskClass taskClass) {
        return permitted(taskClass) && optIns.getOrDefault(tenantId, Set.of()).contains(taskClass);
    }

    public BigDecimal thresholdFor(String tenantId) {
        return thresholds.getOrDefault(tenantId, defaultThreshold);
    }
}

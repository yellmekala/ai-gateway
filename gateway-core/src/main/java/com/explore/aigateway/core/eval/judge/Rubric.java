// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.eval.judge;

import com.explore.aigateway.core.eval.EvalRuleViolation;

import java.math.BigDecimal;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * What a model-graded judge is asked to score (Phase 14.1, ADR-22). Each criterion gets an integer from
 * {@value #MIN_SCORE} to {@value #MAX_SCORE}. The rubric is code, versioned: a score is only comparable with a
 * score from the same rubric id and version, so both are stored on every judge record.
 * <p>
 * The rubric is advisory input to a human reviewer. Nothing in promotion reads it.
 */
public record Rubric(String id, int version, List<Criterion> criteria) {

    public static final int MIN_SCORE = 1;
    public static final int MAX_SCORE = 5;
    static final Pattern KEY = Pattern.compile("[a-z][a-z_]{0,31}");

    /** One scored dimension. {@code description} is shown to the judge; it is fixed text, never caller input. */
    public record Criterion(String key, BigDecimal weight, String description) {
        public Criterion {
            if (key == null || !KEY.matcher(key).matches()) {
                throw new EvalRuleViolation(EvalRuleViolation.Rule.INVALID_POLICY,
                        "A criterion key is lowercase letters and '_' (at most 32).");
            }
            Objects.requireNonNull(description, "description");
            if (weight == null || weight.signum() <= 0) {
                throw new EvalRuleViolation(EvalRuleViolation.Rule.INVALID_POLICY, "A criterion weight is positive.");
            }
        }
    }

    /** The one rubric the gateway ships. A change of wording or weight is a new version, never an edit. */
    public static final Rubric ANSWER_QUALITY_V1 = new Rubric("answer-quality", 1, List.of(
            new Criterion("relevance", new BigDecimal("2"), "Does the answer address what the input asks?"),
            new Criterion("faithfulness", new BigDecimal("2"),
                    "Does the answer avoid stating things the input does not support?"),
            new Criterion("format", BigDecimal.ONE, "Is the answer in the shape the task asks for?")));

    public Rubric {
        Objects.requireNonNull(id, "id");
        if (version < 1) {
            throw new EvalRuleViolation(EvalRuleViolation.Rule.INVALID_POLICY, "A rubric version starts at 1.");
        }
        if (criteria == null || criteria.isEmpty()) {
            throw new EvalRuleViolation(EvalRuleViolation.Rule.INVALID_POLICY, "A rubric needs a criterion.");
        }
        Set<String> keys = new LinkedHashSet<>();
        for (Criterion c : criteria) {
            if (!keys.add(c.key())) {
                throw new EvalRuleViolation(EvalRuleViolation.Rule.INVALID_POLICY, "Duplicate criterion " + c.key());
            }
        }
        criteria = List.copyOf(criteria);
    }

    public Set<String> keys() {
        Set<String> keys = new LinkedHashSet<>();
        criteria.forEach(c -> keys.add(c.key()));
        return keys;
    }
}

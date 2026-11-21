// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.eval;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * One row of a dataset: the variables to render the prompt with, and one assertion about the answer.
 * <p>
 * {@code caseKey} is the stable name a failing-case list uses. Variables are test fixtures and must be
 * synthetic; {@link EvalDataset} refuses a dataset in which a detector finds a structured identifier.
 */
public record EvalCase(String caseKey, Map<String, String> variables, AssertionSpec assertion, BigDecimal weight) {

    public static final Pattern CASE_KEY = Pattern.compile("[a-z0-9][a-z0-9._-]{0,63}");
    public static final BigDecimal MIN_WEIGHT = new BigDecimal("0.01");
    public static final BigDecimal MAX_WEIGHT = new BigDecimal("100.00");

    public EvalCase {
        if (caseKey == null || !CASE_KEY.matcher(caseKey).matches()) {
            throw new EvalRuleViolation(EvalRuleViolation.Rule.INVALID_CASE,
                    "caseKey uses lowercase letters, digits, '.', '_' or '-' (at most 64 characters).");
        }
        Objects.requireNonNull(assertion, "assertion");
        variables = variables == null ? Map.of() : Map.copyOf(variables);
        weight = weight == null ? BigDecimal.ONE.setScale(2) : weight.setScale(2, RoundingMode.HALF_UP);
        if (weight.compareTo(MIN_WEIGHT) < 0 || weight.compareTo(MAX_WEIGHT) > 0) {
            throw new EvalRuleViolation(EvalRuleViolation.Rule.INVALID_CASE, "weight must be between 0.01 and 100.");
        }
    }

    @Override
    public String toString() {
        return "EvalCase[caseKey=" + caseKey + ", variables=" + variables.keySet() + ", assertion=" + assertion
                + ", weight=" + weight + "]";
    }
}

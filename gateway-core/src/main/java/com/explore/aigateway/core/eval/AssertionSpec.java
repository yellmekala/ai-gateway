// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.eval;

import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * One assertion, validated when it is built so a dataset with a malformed or unsafe spec is refused
 * when it is uploaded, not when a run is half way through.
 * <p>
 * Which fields matter depends on the type; fields a type does not use must be absent, so a spec means
 * one thing. A regular expression is compiled here, capped in length, and later run against a
 * step-counting view of the output ({@link AssertionEvaluator}) so a pathological pattern cannot
 * hang an evaluation.
 */
public record AssertionSpec(AssertionType type, String value, Integer number, boolean ignoreCase,
                            List<String> values) {

    public static final int MAX_VALUE_LENGTH = 500;
    public static final int MAX_REGEX_LENGTH = 200;
    public static final int MAX_ONE_OF = 20;

    public AssertionSpec {
        Objects.requireNonNull(type, "type");
        values = values == null ? List.of() : List.copyOf(values);
        switch (type) {
            case EQUALS, CONTAINS, NOT_CONTAINS -> {
                requireText(value, type);
                forbid(number == null && values.isEmpty(), type, "number and values");
            }
            case MATCHES_REGEX -> {
                requireText(value, type);
                forbid(number == null && values.isEmpty(), type, "number and values");
                if (value.length() > MAX_REGEX_LENGTH) {
                    throw bad(type + " pattern is limited to " + MAX_REGEX_LENGTH + " characters.");
                }
                try {
                    Pattern.compile(value, ignoreCase ? Pattern.CASE_INSENSITIVE : 0);
                } catch (PatternSyntaxException e) {
                    throw bad(type + " pattern does not compile.");
                }
            }
            case ONE_OF -> {
                forbid(value == null && number == null, type, "value and number");
                if (values.isEmpty() || values.size() > MAX_ONE_OF) {
                    throw bad("ONE_OF needs between 1 and " + MAX_ONE_OF + " values.");
                }
                values.forEach(v -> requireText(v, type));
            }
            case MIN_LENGTH, MAX_LENGTH, MAX_LINES -> {
                forbid(value == null && values.isEmpty(), type, "value and values");
                if (number == null || number < (type == AssertionType.MAX_LINES ? 1 : 0) || number > 100_000) {
                    throw bad(type + " needs a number in range.");
                }
            }
        }
    }

    private static void requireText(String text, AssertionType type) {
        if (text == null || text.isEmpty() || text.length() > MAX_VALUE_LENGTH) {
            throw bad(type + " needs a non-empty value of at most " + MAX_VALUE_LENGTH + " characters.");
        }
    }

    private static void forbid(boolean ok, AssertionType type, String fields) {
        if (!ok) {
            throw bad(type + " does not use " + fields + ".");
        }
    }

    private static EvalRuleViolation bad(String message) {
        return new EvalRuleViolation(EvalRuleViolation.Rule.INVALID_ASSERTION, message);
    }

    @Override
    public String toString() {
        // The expected text is dataset content, not payload, but there is no reason to print it.
        return "AssertionSpec[type=" + type + "]";
    }
}

// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.eval;

import java.util.regex.Pattern;

/**
 * Evaluates one {@link AssertionSpec} against one output. Pure and deterministic: the same output
 * and spec always give the same result, there is no clock, randomness or network.
 * <p>
 * Reason codes: {@code NO_OUTPUT}, {@code NOT_EQUAL}, {@code MISSING_TEXT}, {@code FORBIDDEN_TEXT},
 * {@code NOT_IN_SET}, {@code NO_MATCH}, {@code TOO_SHORT}, {@code TOO_LONG}, {@code TOO_MANY_LINES},
 * {@code PATTERN_TOO_COSTLY}.
 */
public final class AssertionEvaluator {

    /** Outputs are bounded before matching so a runaway response cannot make an assertion expensive. */
    public static final int MAX_OUTPUT_CHARS = 20_000;
    /** Upper bound on characters a regular expression may read before the assertion fails closed. */
    static final int REGEX_STEP_BUDGET = 2_000_000;

    private AssertionEvaluator() {
    }

    public static AssertionResult evaluate(AssertionSpec spec, String output) {
        if (output == null || output.isBlank()) {
            // An assertion about absent text would pass vacuously; an empty answer is a failure of the case.
            return AssertionResult.fail("NO_OUTPUT");
        }
        String text = output.length() > MAX_OUTPUT_CHARS ? output.substring(0, MAX_OUTPUT_CHARS) : output;
        String trimmed = text.strip();
        boolean ci = spec.ignoreCase();
        return switch (spec.type()) {
            case EQUALS -> same(trimmed, spec.value(), ci) ? AssertionResult.pass() : AssertionResult.fail("NOT_EQUAL");
            case CONTAINS -> contains(text, spec.value(), ci) ? AssertionResult.pass()
                    : AssertionResult.fail("MISSING_TEXT");
            case NOT_CONTAINS -> contains(text, spec.value(), ci) ? AssertionResult.fail("FORBIDDEN_TEXT")
                    : AssertionResult.pass();
            case ONE_OF -> spec.values().stream().anyMatch(v -> same(trimmed, v, ci)) ? AssertionResult.pass()
                    : AssertionResult.fail("NOT_IN_SET");
            case MATCHES_REGEX -> regex(spec, text);
            case MIN_LENGTH -> trimmed.length() >= spec.number() ? AssertionResult.pass()
                    : AssertionResult.fail("TOO_SHORT");
            case MAX_LENGTH -> trimmed.length() <= spec.number() ? AssertionResult.pass()
                    : AssertionResult.fail("TOO_LONG");
            case MAX_LINES -> trimmed.lines().count() <= spec.number() ? AssertionResult.pass()
                    : AssertionResult.fail("TOO_MANY_LINES");
        };
    }

    private static boolean same(String a, String b, boolean ignoreCase) {
        return ignoreCase ? a.equalsIgnoreCase(b) : a.equals(b);
    }

    private static boolean contains(String text, String needle, boolean ignoreCase) {
        if (!ignoreCase) {
            return text.contains(needle);
        }
        return text.toLowerCase(java.util.Locale.ROOT).contains(needle.toLowerCase(java.util.Locale.ROOT));
    }

    private static AssertionResult regex(AssertionSpec spec, String text) {
        Pattern pattern = Pattern.compile(spec.value(), spec.ignoreCase() ? Pattern.CASE_INSENSITIVE : 0);
        try {
            return pattern.matcher(new BudgetedChars(text, REGEX_STEP_BUDGET)).find()
                    ? AssertionResult.pass() : AssertionResult.fail("NO_MATCH");
        } catch (BudgetExceeded e) {
            return AssertionResult.fail("PATTERN_TOO_COSTLY");
        }
    }

    private static final class BudgetExceeded extends RuntimeException {
        BudgetExceeded() {
            super(null, null, false, false);
        }
    }

    /** A CharSequence that counts reads, so catastrophic backtracking ends instead of hanging. */
    private static final class BudgetedChars implements CharSequence {
        private final CharSequence inner;
        private final int[] remaining;

        BudgetedChars(CharSequence inner, int budget) {
            this(inner, new int[]{budget});
        }

        private BudgetedChars(CharSequence inner, int[] remaining) {
            this.inner = inner;
            this.remaining = remaining;
        }

        @Override
        public int length() {
            return inner.length();
        }

        @Override
        public char charAt(int index) {
            if (--remaining[0] < 0) {
                throw new BudgetExceeded();
            }
            return inner.charAt(index);
        }

        @Override
        public CharSequence subSequence(int start, int end) {
            return new BudgetedChars(inner.subSequence(start, end), remaining);
        }

        @Override
        public String toString() {
            return inner.toString();
        }
    }
}

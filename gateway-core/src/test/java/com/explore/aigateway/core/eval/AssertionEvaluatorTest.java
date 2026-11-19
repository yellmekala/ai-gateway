// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.eval;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("Deterministic property evaluators (plan 6.2)")
class AssertionEvaluatorTest {

    private static AssertionSpec equalsTo(String v, boolean ci) {
        return new AssertionSpec(AssertionType.EQUALS, v, null, ci, null);
    }

    private static AssertionResult run(AssertionSpec spec, String output) {
        return AssertionEvaluator.evaluate(spec, output);
    }

    @Test
    @DisplayName("EQUALS compares the trimmed output; case is significant unless asked otherwise")
    void equalsAssertion() {
        assertTrue(run(equalsTo("TIMING", false), "  TIMING\n").passed());
        assertEquals("NOT_EQUAL", run(equalsTo("TIMING", false), "timing").reason());
        assertTrue(run(equalsTo("TIMING", true), "timing").passed());
        assertEquals("NOT_EQUAL", run(equalsTo("TIMING", true), "TIMING.").reason(), "a trailing full stop is a different answer");
    }

    @Test
    void containsAndNotContains() {
        AssertionSpec has = new AssertionSpec(AssertionType.CONTAINS, "break", null, true, null);
        AssertionSpec lacks = new AssertionSpec(AssertionType.NOT_CONTAINS, "as an AI", null, true, null);
        assertTrue(run(has, "One BREAK remains.").passed());
        assertEquals("MISSING_TEXT", run(has, "Nothing remains.").reason());
        assertTrue(run(lacks, "One break remains.").passed());
        assertEquals("FORBIDDEN_TEXT", run(lacks, "As an AI model I cannot.").reason());
    }

    @Test
    void oneOf() {
        AssertionSpec spec = new AssertionSpec(AssertionType.ONE_OF, null, null, true, List.of("TIMING", "AMOUNT"));
        assertTrue(run(spec, "amount").passed());
        assertEquals("NOT_IN_SET", run(spec, "DUPLICATE").reason());
    }

    @Test
    void regexIsAFindNotAFullMatch() {
        AssertionSpec spec = new AssertionSpec(AssertionType.MATCHES_REGEX, "^\\d{3} items?$", null, false, null);
        assertEquals("NO_MATCH", run(spec, "12 items").reason(), "two digits do not satisfy {3}");
        assertTrue(run(spec, "412 item").passed());
        assertEquals("NO_MATCH", run(spec, "twelve items").reason());
    }

    @Test
    void lengthsAndLines() {
        AssertionSpec max = new AssertionSpec(AssertionType.MAX_LENGTH, null, 10, false, null);
        AssertionSpec min = new AssertionSpec(AssertionType.MIN_LENGTH, null, 5, false, null);
        AssertionSpec lines = new AssertionSpec(AssertionType.MAX_LINES, null, 2, false, null);
        assertTrue(run(max, "0123456789").passed());
        assertEquals("TOO_LONG", run(max, "01234567890").reason());
        assertEquals("TOO_SHORT", run(min, "abcd").reason());
        assertTrue(run(lines, "a\nb").passed());
        assertEquals("TOO_MANY_LINES", run(lines, "a\nb\nc").reason());
    }

    @Test
    @DisplayName("no output fails every assertion, including NOT_CONTAINS, which would otherwise pass vacuously")
    void emptyOutputAlwaysFails() {
        for (AssertionType t : AssertionType.values()) {
            AssertionSpec spec = switch (t) {
                case ONE_OF -> new AssertionSpec(t, null, null, false, List.of("x"));
                case MIN_LENGTH, MAX_LENGTH, MAX_LINES -> new AssertionSpec(t, null, 5, false, null);
                default -> new AssertionSpec(t, "x", null, false, null);
            };
            assertEquals("NO_OUTPUT", run(spec, null).reason(), t.name());
            assertEquals("NO_OUTPUT", run(spec, "   ").reason(), t.name());
        }
    }

    @Test
    @DisplayName("the same output and spec always give the same result")
    void deterministic() {
        AssertionSpec spec = new AssertionSpec(AssertionType.MATCHES_REGEX, "[A-Z]{4,}", null, false, null);
        AssertionResult first = run(spec, "label: TIMING");
        for (int i = 0; i < 100; i++) {
            assertEquals(first, run(spec, "label: TIMING"));
        }
    }

    @Test
    @DisplayName("a pattern prone to catastrophic backtracking ends with a failure instead of hanging")
    void pathologicalPatternIsBounded() {
        // Some nested-quantifier patterns are optimised by the JDK; this one is not, and exceeds the read budget.
        AssertionSpec spec = new AssertionSpec(AssertionType.MATCHES_REGEX, "(.*)(.*)(.*)(.*)(.*)x", null, false, null);
        String hostile = "a".repeat(60);
        long start = System.nanoTime();
        AssertionResult result = run(spec, hostile);
        long ms = (System.nanoTime() - start) / 1_000_000;
        assertFalse(result.passed());
        assertEquals("PATTERN_TOO_COSTLY", result.reason());
        assertTrue(ms < 5_000, "took " + ms + " ms");
    }

    @Test
    @DisplayName("a failure reason is a code, never a fragment of the output")
    void reasonsCarryNoOutput() {
        String secret = "zebra-marker-9981";
        for (AssertionSpec spec : List.of(equalsTo("TIMING", false),
                new AssertionSpec(AssertionType.CONTAINS, "needle", null, false, null),
                new AssertionSpec(AssertionType.MAX_LENGTH, null, 3, false, null))) {
            assertFalse(run(spec, secret).reason().contains(secret));
        }
    }

    @Test
    @DisplayName("malformed specs are refused when built, not when a run is half way through")
    void specValidation() {
        assertThrows(EvalRuleViolation.class, () -> new AssertionSpec(AssertionType.EQUALS, null, null, false, null));
        assertThrows(EvalRuleViolation.class, () -> new AssertionSpec(AssertionType.EQUALS, "x", 3, false, null));
        assertThrows(EvalRuleViolation.class, () -> new AssertionSpec(AssertionType.MATCHES_REGEX, "(", null, false, null));
        assertThrows(EvalRuleViolation.class,
                () -> new AssertionSpec(AssertionType.MATCHES_REGEX, "a".repeat(201), null, false, null));
        assertThrows(EvalRuleViolation.class, () -> new AssertionSpec(AssertionType.ONE_OF, null, null, false, List.of()));
        assertThrows(EvalRuleViolation.class, () -> new AssertionSpec(AssertionType.MAX_LENGTH, null, -1, false, null));
        assertThrows(EvalRuleViolation.class, () -> new AssertionSpec(AssertionType.MAX_LINES, null, 0, false, null));
    }

    @Test
    @DisplayName("output is bounded before matching")
    void hugeOutputIsBounded() {
        AssertionSpec spec = new AssertionSpec(AssertionType.CONTAINS, "tail-marker", null, false, null);
        String huge = "x".repeat(AssertionEvaluator.MAX_OUTPUT_CHARS) + "tail-marker";
        assertEquals("MISSING_TEXT", run(spec, huge).reason(), "text past the bound is not read");
    }
}

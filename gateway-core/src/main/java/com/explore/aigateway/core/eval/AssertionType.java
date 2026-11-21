// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.eval;

/**
 * The deterministic checks an evaluation case can make about a model's output. Each is a pure
 * function of the output text and the spec: no model grading, no similarity, no judgement.
 * <p>
 * What this set can and cannot say is stated in the README: it asserts properties of the text
 * (the exact label, a required or forbidden phrase, a length, a pattern). It does not say the
 * answer is good.
 */
public enum AssertionType {
    /** The trimmed output equals {@code value}. */
    EQUALS,
    /** The output contains {@code value}. */
    CONTAINS,
    /** The output does not contain {@code value}. */
    NOT_CONTAINS,
    /** The trimmed output equals one of {@code values}. */
    ONE_OF,
    /** The output has a match for the regular expression {@code value} (a find, not a full match). */
    MATCHES_REGEX,
    /** The trimmed output has at least {@code number} characters. */
    MIN_LENGTH,
    /** The trimmed output has at most {@code number} characters. */
    MAX_LENGTH,
    /** The trimmed output has at most {@code number} lines. */
    MAX_LINES
}

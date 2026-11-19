// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.comparison;

import java.util.List;

/**
 * The fixed question set of plan 3.8, shared by the live run and the 11.9 comparison so both providers answer the
 * same six questions. Short answers keep the runs cheap and the property checks simple: each check is a lower-case
 * substring, deterministic, and says nothing about quality.
 */
public final class ComparisonQuestions {

    public record Question(String id, String taskClass, String text, String expected) {
    }

    public static final List<Question> QUESTIONS = List.of(
            new Question("q1-arith", "REASONING",
                    "What is 17 multiplied by 23? Reply with the number only.", "391"),
            new Question("q2-capital", "SUMMARY",
                    "What is the capital city of Japan? Reply with one word.", "tokyo"),
            new Question("q3-classify", "CLASSIFICATION",
                    "Classify the sentiment of: 'The settlement batch failed again and nobody was told.' "
                            + "Reply with exactly one word: POSITIVE, NEGATIVE or NEUTRAL.", "negative"),
            new Question("q4-extract", "EXTRACTION",
                    "Extract the ISO currency code from: 'Wire of 1,250.00 EUR received on 3 March.' "
                            + "Reply with the code only.", "eur"),
            new Question("q5-summary", "SUMMARY",
                    "In at most ten words, say what a reconciliation break is in banking.", "match"),
            new Question("q6-reasoning", "REASONING",
                    "A ledger shows debits of 120 and credits of 95. What is the net balance? "
                            + "Reply with the signed number only, debits positive.", "25"));

    private ComparisonQuestions() {
    }
}

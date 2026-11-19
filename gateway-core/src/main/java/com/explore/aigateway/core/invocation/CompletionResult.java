// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.invocation;

import java.util.List;
import java.util.Objects;

/**
 * What a provider returned, normalized.
 * <p>
 * The output text travels back to the caller and nowhere else: it is not written to the ledger,
 * not logged and not put on an event. {@code toString()} leaves it out for that reason.
 * <p>
 * {@code usage} is null when the provider reported none. The adapter does not invent a number; the
 * gateway estimates it and labels the ledger row {@code ESTIMATED} (see {@code UsageAttribution}).
 * <p>
 * {@code toolCalls} (D1.3.1, ADR-24) are present only when {@code finishReason} is {@link FinishReason#TOOL_CALLS}.
 * Their arguments are payload under the same rule as the output; only the names and the count reach the ledger.
 */
public record CompletionResult(String output,
                               FinishReason finishReason,
                               UsageReport usage,
                               String providerRequestRef,
                               ExecutionCertainty certainty,
                               List<ToolCall> toolCalls) {

    public CompletionResult {
        Objects.requireNonNull(output, "output");
        Objects.requireNonNull(finishReason, "finishReason");
        Objects.requireNonNull(certainty, "certainty");
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
        if (finishReason == FinishReason.TOOL_CALLS && toolCalls.isEmpty()) {
            throw new IllegalArgumentException("a TOOL_CALLS finish carries at least one tool call");
        }
        if (finishReason != FinishReason.TOOL_CALLS && !toolCalls.isEmpty()) {
            throw new IllegalArgumentException("tool calls come only with a TOOL_CALLS finish");
        }
    }

    /** A text answer: no tool calls. */
    public CompletionResult(String output, FinishReason finishReason, UsageReport usage, String providerRequestRef,
                            ExecutionCertainty certainty) {
        this(output, finishReason, usage, providerRequestRef, certainty, List.of());
    }

    @Override
    public String toString() {
        return "CompletionResult[finishReason=" + finishReason + ", usage=" + usage
                + ", providerRequestRef=" + providerRequestRef + ", output=<redacted>, toolCalls="
                + toolCalls.size() + " redacted]";
    }
}

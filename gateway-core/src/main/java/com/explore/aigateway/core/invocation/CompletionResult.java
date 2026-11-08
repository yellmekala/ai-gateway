package com.explore.aigateway.core.invocation;

import java.util.Objects;

/**
 * What a provider returned, normalized.
 * <p>
 * The output text travels back to the caller and nowhere else: it is not written to the ledger,
 * not logged and not put on an event. {@code toString()} leaves it out for that reason.
 */
public record CompletionResult(String output,
                               FinishReason finishReason,
                               UsageReport usage,
                               String providerRequestRef,
                               ExecutionCertainty certainty) {

    public CompletionResult {
        Objects.requireNonNull(output, "output");
        Objects.requireNonNull(finishReason, "finishReason");
        Objects.requireNonNull(usage, "usage");
        Objects.requireNonNull(certainty, "certainty");
    }

    @Override
    public String toString() {
        return "CompletionResult[finishReason=" + finishReason + ", usage=" + usage
                + ", providerRequestRef=" + providerRequestRef + ", output=<redacted>]";
    }
}

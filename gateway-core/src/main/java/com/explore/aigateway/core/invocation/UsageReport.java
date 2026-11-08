package com.explore.aigateway.core.invocation;

import java.util.Objects;

public record UsageReport(int inputTokens, int outputTokens, int cachedInputTokens, UsageSource source) {

    public UsageReport {
        if (inputTokens < 0 || outputTokens < 0 || cachedInputTokens < 0) {
            throw new IllegalArgumentException("token counts cannot be negative");
        }
        Objects.requireNonNull(source, "source");
    }

    public int totalTokens() {
        return inputTokens + outputTokens;
    }
}

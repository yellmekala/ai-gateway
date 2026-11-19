package com.explore.aigateway.core.tools;

/**
 * Per-run limits for an agent loop that calls through the gateway (D1.3.1, ADR-24), keyed by tenant and the
 * caller's {@code X-Agent-Run-Id}.
 * <p>
 * {@code maxSteps} counts admitted steps; {@code maxTokens} counts input plus output tokens the run's steps were
 * charged for. A step is admitted while both are under their limit, so the step that crosses the token limit is the
 * last one: the limit bounds a runaway loop, it is not a precise spend cap (the tenant budget is that).
 */
public record AgentRunLimits(int maxSteps, long maxTokens) {

    public static final AgentRunLimits DEFAULTS = new AgentRunLimits(12, 40_000);

    public AgentRunLimits {
        if (maxSteps < 1 || maxSteps > 1000) {
            throw new IllegalArgumentException("maxSteps must be between 1 and 1000");
        }
        if (maxTokens < 1) {
            throw new IllegalArgumentException("maxTokens must be positive");
        }
    }
}

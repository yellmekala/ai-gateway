package com.explore.aigateway.core.invocation;

/**
 * What the caller is asking for, in terms the gateway can route on.
 * <p>
 * Callers declare a task class and capabilities, never a provider or a model (ADR-6). The gateway
 * owns the mapping from task to model, which is what lets a model be swapped without every consumer
 * redeploying.
 */
public enum TaskClass {
    SUMMARY,
    EXTRACTION,
    REASONING,
    CLASSIFICATION,
    EMBEDDING,
    /**
     * One step of a caller's agent loop (D1.3.1, ADR-24): the request offers tools and the answer may be tool calls
     * rather than text. Only this class may carry tools, and it must. Never served from or written to a cache.
     */
    AGENT_TOOL_STEP
}

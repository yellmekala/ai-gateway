package com.explore.aigateway.core.invocation;

/**
 * Why the model stopped. {@link #TOOL_CALLS} (D1.3.1) means it asked the caller to run one or more of the offered
 * tools; the calls are on {@link CompletionResult#toolCalls()} and the caller decides whether to run them.
 */
public enum FinishReason {
    STOP,
    LENGTH,
    CONTENT_FILTER,
    TOOL_CALLS,
    OTHER
}

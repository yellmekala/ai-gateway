package com.explore.aigateway.core.invocation;

/**
 * Whether the provider actually did the work.
 * <p>
 * {@code UNKNOWN} is the state most systems pretend does not exist. A timeout after the request
 * bytes left this process means the provider may have run the call and billed for it. Treating that
 * as "failed" and retrying is how a tenant gets charged twice for one question.
 */
public enum ExecutionCertainty {
    EXECUTED,
    NOT_EXECUTED,
    UNKNOWN
}

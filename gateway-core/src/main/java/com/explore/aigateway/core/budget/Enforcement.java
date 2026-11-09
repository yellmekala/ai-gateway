package com.explore.aigateway.core.budget;

/** What a limit does when it is reached. */
public enum Enforcement {
    /** Refuse the call with {@code BUDGET_BLOCKED}. */
    HARD_STOP,
    /** Let the call through and record that the limit was passed. */
    ALERT_ONLY
}

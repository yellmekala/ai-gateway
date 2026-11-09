package com.explore.aigateway.core.security;

/** What the gateway does with a screened request. ANNOTATE lets it through and says so. */
public enum RiskAction {
    ALLOW,
    ANNOTATE,
    BLOCK
}

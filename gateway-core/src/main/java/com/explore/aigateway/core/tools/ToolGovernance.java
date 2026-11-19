package com.explore.aigateway.core.tools;

import java.util.Objects;

/**
 * The tool-calling controls the invocation flow consults (D1.3.1, ADR-24): the per-client allow-list, the per-run
 * limits and the store that counts against them. The gateway forwards tools and returns tool calls; nothing here
 * runs a tool.
 */
public record ToolGovernance(ToolAllowList allowList, AgentRunLimits limits, AgentRunStore runs) {

    public ToolGovernance {
        Objects.requireNonNull(allowList, "allowList");
        Objects.requireNonNull(limits, "limits");
        Objects.requireNonNull(runs, "runs");
    }

    /** No client may offer a tool. The default for wiring that does not configure tool calling. */
    public static ToolGovernance denyAll() {
        return new ToolGovernance(ToolAllowList.denyAll(), AgentRunLimits.DEFAULTS, new InMemoryAgentRunStore());
    }
}

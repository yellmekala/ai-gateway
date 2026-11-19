// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.ledger;

import java.util.Collection;
import java.util.List;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * What a ledger row records about an agent step (D1.3.1, ADR-24): the run it belongs to, the tool names offered and
 * called, and how many calls the model asked for. Names and counts only, never arguments or results.
 * <p>
 * Tool names are bounded identifiers ({@code [A-Za-z0-9_-]{1,64}}) on the calling client's allow-list, so they are
 * configuration, not payload. The constructor refuses anything else, so a free-text value cannot reach the row
 * through this type. The run id is the caller's correlation id for its loop, validated at the edge.
 */
public record ToolActivity(String agentRunId, List<String> offered, List<String> called, int callCount) {

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Pattern RUN_ID = Pattern.compile("[A-Za-z0-9._:-]{8,128}");

    public ToolActivity {
        if (agentRunId != null && !RUN_ID.matcher(agentRunId).matches()) {
            throw new IllegalArgumentException("agentRunId is not a run identifier");
        }
        offered = names(offered);
        called = names(called);
        if (callCount < 0) {
            throw new IllegalArgumentException("callCount cannot be negative");
        }
    }

    /** A step whose answer is not known yet: what was offered, nothing called. */
    public static ToolActivity offered(String agentRunId, Collection<String> offered) {
        return new ToolActivity(agentRunId, List.copyOf(offered), List.of(), 0);
    }

    public ToolActivity withCalls(Collection<String> calledNames) {
        return new ToolActivity(agentRunId, offered, List.copyOf(calledNames), calledNames.size());
    }

    /** Distinct names, sorted, so two rows for the same step compare equal whatever order the model used. */
    private static List<String> names(Collection<String> names) {
        if (names == null || names.isEmpty()) {
            return List.of();
        }
        TreeSet<String> sorted = new TreeSet<>();
        for (String name : names) {
            if (name == null || !NAME.matcher(name).matches()) {
                throw new IllegalArgumentException("a tool name is not an identifier");
            }
            sorted.add(name);
        }
        return List.copyOf(sorted);
    }

    /** Comma-joined, for the ledger column; null when empty. */
    public static String joined(List<String> names) {
        return names == null || names.isEmpty() ? null : String.join(",", names);
    }

    public static List<String> split(String joined) {
        return joined == null || joined.isBlank() ? List.of() : List.of(joined.split(","));
    }

    public boolean isEmpty() {
        return agentRunId == null && offered.isEmpty() && called.isEmpty() && callCount == 0;
    }

    @Override
    public String toString() {
        return "ToolActivity[agentRunId=" + agentRunId + ", offered=" + offered + ", called=" + called
                + ", callCount=" + callCount + "]";
    }
}

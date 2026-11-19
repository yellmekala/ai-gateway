// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.tools;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

/**
 * The same rules as the Postgres store, in memory, for unit-test wiring only. The application uses the JDBC store.
 */
public final class InMemoryAgentRunStore implements AgentRunStore {

    private final Map<String, RunUsage> runs = new HashMap<>();

    @Override
    public synchronized Admission admitStep(String tenantId, String agentRunId, AgentRunLimits limits, Instant now) {
        String key = tenantId + '\u0000' + agentRunId;
        RunUsage current = runs.getOrDefault(key, new RunUsage(0, 0));
        if (current.steps() >= limits.maxSteps()) {
            return new Admission.Refused(current, "STEPS");
        }
        if (current.tokens() >= limits.maxTokens()) {
            return new Admission.Refused(current, "TOKENS");
        }
        RunUsage after = new RunUsage(current.steps() + 1, current.tokens());
        runs.put(key, after);
        return new Admission.Admitted(after);
    }

    @Override
    public synchronized void returnStep(String tenantId, String agentRunId, Instant now) {
        runs.computeIfPresent(tenantId + '\u0000' + agentRunId,
                (k, u) -> new RunUsage(Math.max(0, u.steps() - 1), u.tokens()));
    }

    @Override
    public synchronized void addTokens(String tenantId, String agentRunId, long tokens, Instant now) {
        runs.merge(tenantId + '\u0000' + agentRunId, new RunUsage(0, Math.max(0, tokens)),
                (a, b) -> new RunUsage(a.steps(), a.tokens() + b.tokens()));
    }
}

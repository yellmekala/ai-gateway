// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.tools;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("Tool allow-list and agent run limits (D1.3.1)")
class ToolGovernanceTest {

    @Test
    @DisplayName("deny by default: no client id, or an unlisted client, may offer nothing")
    void denyByDefault() {
        ToolAllowList list = new ToolAllowList(Map.of("ops-agent-gateway", List.of("queryPrometheus", "searchLogs")));

        assertEquals(List.of(), list.notAllowed("ops-agent-gateway", List.of("searchLogs", "queryPrometheus")));
        assertEquals(List.of("deleteEverything"), list.notAllowed("ops-agent-gateway",
                List.of("queryPrometheus", "deleteEverything")));
        assertEquals(List.of("searchLogs"), list.notAllowed(null, List.of("searchLogs")));
        assertEquals(List.of("searchLogs"), list.notAllowed("someone-else", List.of("searchLogs")));
        assertEquals(List.of("a"), ToolAllowList.denyAll().notAllowed("ops-agent-gateway", List.of("a")));
    }

    @Test
    @DisplayName("steps: admitted up to the limit, then refused with STEPS; a returned step can be used again")
    void stepLimit() {
        InMemoryAgentRunStore store = new InMemoryAgentRunStore();
        AgentRunLimits limits = new AgentRunLimits(2, 1000);
        Instant now = Instant.now();

        assertInstanceOf(AgentRunStore.Admission.Admitted.class, store.admitStep("t", "run-1", limits, now));
        assertInstanceOf(AgentRunStore.Admission.Admitted.class, store.admitStep("t", "run-1", limits, now));
        AgentRunStore.Admission third = store.admitStep("t", "run-1", limits, now);
        assertEquals("STEPS", ((AgentRunStore.Admission.Refused) third).limit());
        assertInstanceOf(AgentRunStore.Admission.Admitted.class, store.admitStep("other-tenant", "run-1", limits, now),
                "the same run id under another tenant is another run");

        store.returnStep("t", "run-1", now);
        assertInstanceOf(AgentRunStore.Admission.Admitted.class, store.admitStep("t", "run-1", limits, now));
    }

    @Test
    @DisplayName("tokens: once the run has used its budget the next step is refused with TOKENS")
    void tokenBudget() {
        InMemoryAgentRunStore store = new InMemoryAgentRunStore();
        AgentRunLimits limits = new AgentRunLimits(12, 100);
        Instant now = Instant.now();

        assertInstanceOf(AgentRunStore.Admission.Admitted.class, store.admitStep("t", "run-2", limits, now));
        store.addTokens("t", "run-2", 150, now);
        AgentRunStore.Admission refused = store.admitStep("t", "run-2", limits, now);
        assertEquals("TOKENS", ((AgentRunStore.Admission.Refused) refused).limit());
        assertEquals(150, refused.usage().tokens());
    }

    @Test
    @DisplayName("limits are bounded and the contract defaults are 12 steps and 40 000 tokens")
    void limits() {
        assertEquals(12, AgentRunLimits.DEFAULTS.maxSteps());
        assertEquals(40_000, AgentRunLimits.DEFAULTS.maxTokens());
        assertThrows(IllegalArgumentException.class, () -> new AgentRunLimits(0, 10));
        assertThrows(IllegalArgumentException.class, () -> new AgentRunLimits(1, 0));
        assertTrue(ToolGovernance.denyAll().allowList().allowedFor("anyone").isEmpty());
    }
}

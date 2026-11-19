// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.invocation;

import com.explore.aigateway.adapters.provider.stub.StubModelProvider;
import com.explore.aigateway.api.error.GatewayException;
import com.explore.aigateway.core.catalogue.ModelCatalogue;
import com.explore.aigateway.core.catalogue.ModelDescriptor;
import com.explore.aigateway.core.catalogue.ModelLifecycle;
import com.explore.aigateway.core.idempotency.IdempotencyPolicy;
import com.explore.aigateway.core.idempotency.IdempotencyState;
import com.explore.aigateway.core.invocation.ExecutionCertainty;
import com.explore.aigateway.core.invocation.FinishReason;
import com.explore.aigateway.core.invocation.InvocationStatus;
import com.explore.aigateway.core.invocation.Message;
import com.explore.aigateway.core.invocation.MessageRole;
import com.explore.aigateway.core.invocation.TaskClass;
import com.explore.aigateway.core.invocation.ToolDefinition;
import com.explore.aigateway.core.ledger.LedgerEntry;
import com.explore.aigateway.core.pricing.PriceEntry;
import com.explore.aigateway.core.provider.Capability;
import com.explore.aigateway.core.provider.ProviderExecutor;
import com.explore.aigateway.core.provider.ProviderId;
import com.explore.aigateway.core.routing.ModelRouter;
import com.explore.aigateway.core.tenant.TenantContext;
import com.explore.aigateway.core.tokens.TokenEstimator;
import com.explore.aigateway.core.tools.AgentRunLimits;
import com.explore.aigateway.core.tools.InMemoryAgentRunStore;
import com.explore.aigateway.core.tools.ToolAllowList;
import com.explore.aigateway.core.tools.ToolGovernance;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionOperations;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * D1.3.1: the agent-step paths of {@link InvocationService} that the shared integration context cannot reach (no
 * tool-capable model, a model that asks for a tool nobody offered, a tiny token budget), on the in-memory doubles of
 * {@link LedgerCompletenessTest}. The same paths against Postgres are in {@code ToolCallingIT}.
 */
@DisplayName("Agent tool steps in the invocation service (D1.3.1)")
class ToolStepServiceTest {

    private static final TenantContext AGENT = new TenantContext("tenant-tools", "svc-agent", Set.of(), "agent-client");
    private static final List<ToolDefinition> TOOLS = List.of(
            new ToolDefinition("readRunbook", "", "{\"type\":\"object\"}"),
            new ToolDefinition("searchLogs", "", "{\"type\":\"object\"}"));
    private static final PriceEntry PRICE = new PriceEntry(UUID.randomUUID(), "m", "test-prices", "local",
            new BigDecimal("0.00100000"), new BigDecimal("0.00200000"), null, Instant.EPOCH);

    private static final class Fixture {
        final LedgerCompletenessTest.MemoryLedger ledger = new LedgerCompletenessTest.MemoryLedger();
        final LedgerCompletenessTest.MemoryIdempotency idempotency = new LedgerCompletenessTest.MemoryIdempotency();
        final InvocationService service;

        Fixture(Set<Capability> capabilities, AgentRunLimits limits) {
            ModelDescriptor model = new ModelDescriptor("stub-echo", ProviderId.STUB, "stub-echo", capabilities, 128000,
                    4096, "local", ModelLifecycle.ACTIVE, false, "o200k_base");
            ModelCatalogue catalogue = new ModelCatalogue() {
                @Override
                public Optional<ModelDescriptor> findModel(String modelKey) {
                    return "stub-echo".equals(modelKey) ? Optional.of(model) : Optional.empty();
                }

                @Override
                public Optional<PriceEntry> priceInForce(String modelKey, String region, Instant at) {
                    return Optional.of(PRICE);
                }
            };
            TokenEstimator estimator = new TokenEstimator();
            GovernanceDoubles gov = new GovernanceDoubles(1_000_000, Set.of(), 8);
            service = new InvocationService(idempotency, new IdempotencyPolicy(Duration.ofHours(1)), ledger,
                    new LedgerCompletenessTest.MemoryOutbox(), new LedgerCompletenessTest.ActivePrompts(),
                    new ModelRouter(catalogue, List.of("stub-echo"), Set.of(ProviderId.STUB), estimator),
                    new ProviderRegistry(List.of(new StubModelProvider())),
                    new ProviderExecutor(new ProviderExecutor.RetryPolicy(2, Duration.ZERO), d -> { }),
                    estimator, TransactionOperations.withoutTransaction(), Clock.systemUTC(), "p1", gov.governance);
            service.toolGovernance(new ToolGovernance(
                    new ToolAllowList(Map.of("agent-client", List.of("readRunbook", "searchLogs"))), limits,
                    new InMemoryAgentRunStore()));
        }

        Fixture() {
            this(Set.of(Capability.CHAT, Capability.TOOL_CALLING), new AgentRunLimits(12, 40_000));
        }
    }

    private static InvocationCommand step(String user, String runId) {
        return new InvocationCommand(TaskClass.AGENT_TOOL_STEP, List.of(new Message(MessageRole.USER, user)), null,
                null, TOOLS, runId);
    }

    @Test
    @DisplayName("a tool step round trip: TOOL_CALLS with calls, one row with run id, names offered and called")
    void roundTrip() {
        Fixture f = new Fixture();
        InvocationResult r = f.service.invoke(AGENT, "key-tool-1", step("triage [[stub:toolcall=searchLogs]]",
                "run-00000001"));

        assertEquals(FinishReason.TOOL_CALLS, r.finishReason());
        assertEquals("searchLogs", r.toolCalls().get(0).name());
        assertEquals(1, f.ledger.rows.size());
        LedgerEntry row = f.ledger.rows.get(0);
        assertEquals("run-00000001", row.toolActivity().agentRunId());
        assertEquals(List.of("readRunbook", "searchLogs"), row.toolActivity().offered());
        assertEquals(List.of("searchLogs"), row.toolActivity().called());
        assertEquals(1, row.toolActivity().callCount());
        assertEquals(FinishReason.TOOL_CALLS, row.finishReason());
        assertNull(row.cacheTier(), "no cache is consulted for an agent step");
    }

    @Test
    @DisplayName("no tool-capable model: 422 TOOLS_NOT_SUPPORTED, one row, nothing sent, key released")
    void toolsNotSupported() {
        Fixture f = new Fixture(Set.of(Capability.CHAT, Capability.STREAMING), new AgentRunLimits(12, 40_000));
        GatewayException e = assertThrows(GatewayException.class,
                () -> f.service.invoke(AGENT, "key-tool-2", step("go", "run-00000002")));

        assertEquals(422, e.status().value());
        assertEquals("TOOLS_NOT_SUPPORTED", e.code());
        assertEquals(1, f.ledger.rows.size());
        LedgerEntry row = f.ledger.rows.get(0);
        assertEquals(InvocationStatus.PROVIDER_CONTRACT_FAILURE, row.status());
        assertEquals(ExecutionCertainty.NOT_EXECUTED, row.executionCertainty());
        assertNull(row.modelKey());
        assertTrue(f.idempotency.records.isEmpty(), "the key is released so a retry after a catalogue fix is allowed");
    }

    @Test
    @DisplayName("a model asking for a tool nobody offered: 502 contract failure, charged, no call handed back")
    void unofferedToolCall() {
        Fixture f = new Fixture();
        GatewayException e = assertThrows(GatewayException.class,
                () -> f.service.invoke(AGENT, "key-tool-3", step("go [[stub:toolcall=deleteEverything]]",
                        "run-00000003")));

        assertEquals(502, e.status().value());
        LedgerEntry row = f.ledger.rows.get(0);
        assertEquals(InvocationStatus.PROVIDER_CONTRACT_FAILURE, row.status());
        assertEquals(ExecutionCertainty.EXECUTED, row.executionCertainty());
        assertEquals(FinishReason.TOOL_CALLS, row.finishReason());
        assertEquals(List.of(), row.toolActivity().called(), "an unoffered name never reaches the ledger");
    }

    @Test
    @DisplayName("a replayed step is not a new step, returns its finish reason and no tool calls")
    void replayDoesNotCountAStep() {
        Fixture f = new Fixture(Set.of(Capability.CHAT, Capability.TOOL_CALLING), new AgentRunLimits(1, 40_000));
        InvocationCommand command = step("go [[stub:toolcall=readRunbook]]", "run-00000004");
        f.service.invoke(AGENT, "key-tool-4", command);
        assertEquals(IdempotencyState.COMPLETED,
                f.idempotency.records.get("tenant-tools\u0000key-tool-4").state());

        InvocationResult replay = f.service.invoke(AGENT, "key-tool-4", command);
        assertEquals(InvocationStatus.IDEMPOTENT_REPLAY, replay.status());
        assertEquals(FinishReason.TOOL_CALLS, replay.finishReason());
        assertTrue(replay.toolCalls().isEmpty(), "tool calls were never kept, so a replay cannot return them");

        GatewayException limit = assertThrows(GatewayException.class,
                () -> f.service.invoke(AGENT, "key-tool-5", step("next", "run-00000004")));
        assertEquals("AGENT_RUN_LIMIT", limit.code());
        assertEquals(2, f.ledger.rows.size(), "the refused step wrote no row");
    }

    @Test
    @DisplayName("token budget: once a run's charged tokens reach it, the next step is 429 AGENT_RUN_LIMIT (TOKENS)")
    void tokenBudget() {
        Fixture f = new Fixture(Set.of(Capability.CHAT, Capability.TOOL_CALLING), new AgentRunLimits(12, 3));
        f.service.invoke(AGENT, "key-tool-6", step("one two three four five", "run-00000006"));

        GatewayException e = assertThrows(GatewayException.class,
                () -> f.service.invoke(AGENT, "key-tool-7", step("again", "run-00000006")));
        assertEquals(429, e.status().value());
        assertEquals("AGENT_RUN_LIMIT", e.code());
        assertEquals("TOKENS", e.toApiError().details().get("limit"));
        assertEquals(1, f.ledger.rows.size());
    }

    @Test
    @DisplayName("a client without the tool on its allow-list, or a token with no client: 403 TOOL_NOT_ALLOWED, no row")
    void allowList() {
        Fixture f = new Fixture();
        TenantContext noClient = new TenantContext("tenant-tools", "svc-agent", Set.of());
        GatewayException e = assertThrows(GatewayException.class,
                () -> f.service.invoke(noClient, "key-tool-8", step("go", "run-00000008")));
        assertEquals(403, e.status().value());
        assertEquals("TOOL_NOT_ALLOWED", e.code());

        InvocationCommand wider = new InvocationCommand(TaskClass.AGENT_TOOL_STEP,
                List.of(new Message(MessageRole.USER, "go")), null, null,
                List.of(new ToolDefinition("readRunbook", "", "{\"type\":\"object\"}"),
                        new ToolDefinition("restartService", "", "{\"type\":\"object\"}")), "run-00000009");
        GatewayException widerRefused = assertThrows(GatewayException.class,
                () -> f.service.invoke(AGENT, "key-tool-9", wider));
        assertEquals(List.of("restartService"), widerRefused.toApiError().details().get("tools"));
        assertTrue(f.ledger.rows.isEmpty());
        assertTrue(f.idempotency.records.isEmpty(), "refused before the claim");
    }
}

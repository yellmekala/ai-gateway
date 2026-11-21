// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.invocation;

import com.explore.aigateway.api.invocation.LedgerCompletenessTest.Fixture;
import com.explore.aigateway.core.idempotency.IdempotencyPolicy;
import com.explore.aigateway.core.invocation.InvocationStatus;
import com.explore.aigateway.core.invocation.TaskClass;
import com.explore.aigateway.core.provider.ProviderExecutor;
import com.explore.aigateway.core.provider.ProviderId;
import com.explore.aigateway.core.routing.ModelRouter;
import com.explore.aigateway.core.sensitivity.DataSensitivity;
import com.explore.aigateway.core.sensitivity.SensitivityClassifier;
import com.explore.aigateway.core.sensitivity.SensitivityPolicy;
import com.explore.aigateway.core.tenant.TenantContext;
import com.explore.aigateway.core.tokens.TokenEstimator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionOperations;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 13.2, ADR-20: an entry stored for one sensitivity level is never served to a request at another, and a
 * RESTRICTED request never touches the semantic cache.
 * <p>
 * One model, cleared for RESTRICTED, serves every level, so the model is not what separates the entries: only the
 * level can. Two services share one cache and one provider and differ only in the tenant's minimum level.
 */
@DisplayName("Sensitivity is part of the cache identity, and RESTRICTED skips the semantic cache (13.2)")
class SensitivityCacheKeyTest {

    private static final TenantContext TENANT = new TenantContext("tenant-ledger", "user-1", Set.of());

    private static InvocationService serviceAt(Fixture f, DataSensitivity minimum) {
        Governance g = f.gov.governance;
        Governance withLevel = new Governance(g.budget(), g.budgetStore(), g.cache(), g.semanticCache(),
                g.embeddings(), g.semanticPolicy(), g.semanticTtl(), g.tenantLimiter(), g.guards(), g.callDeadline(),
                g.screen(), g.rateLimiter(), g.securityAudit(), g.streaming(),
                new SensitivityClassifier(new SensitivityPolicy(minimum, Map.of())));
        TokenEstimator estimator = new TokenEstimator();
        ModelRouter router = new ModelRouter(new LedgerCompletenessTest.OneModelCatalogue(), List.of("stub-private"),
                Set.of(ProviderId.STUB), estimator);
        return new InvocationService(f.idempotency, new IdempotencyPolicy(Duration.ofHours(1)), f.ledger, f.outbox,
                f.prompts, router, new ProviderRegistry(List.of(f.provider)),
                new ProviderExecutor(new ProviderExecutor.RetryPolicy(2, Duration.ZERO), d -> { }),
                estimator, TransactionOperations.withoutTransaction(), Clock.systemUTC(), "p1", withLevel);
    }

    @Test
    @DisplayName("a PUBLIC entry is not served to a RESTRICTED request, nor the reverse, and each level still hits its own")
    void entriesDoNotCrossLevels() {
        Fixture f = new Fixture(List.of("stub-private"));
        InvocationService open = serviceAt(f, DataSensitivity.PUBLIC);
        InvocationService vault = serviceAt(f, DataSensitivity.RESTRICTED);
        var same = LedgerCompletenessTest.command("what is the settlement cycle for domestic transfers");

        assertEquals(InvocationStatus.OK, open.invoke(TENANT, "key-lvl-1", same).status());
        assertEquals(InvocationStatus.OK, vault.invoke(TENANT, "key-lvl-2", same).status(),
                "the PUBLIC entry must not answer a RESTRICTED request");
        assertEquals(2, f.provider.calls, "two different levels, two sends");

        assertEquals(InvocationStatus.CACHE_HIT_EXACT, open.invoke(TENANT, "key-lvl-3", same).status());
        assertEquals(InvocationStatus.CACHE_HIT_EXACT, vault.invoke(TENANT, "key-lvl-4", same).status());
        assertEquals(2, f.provider.calls, "each level is served from its own entry");
        assertEquals(2, f.gov.cache.entries.size(), "one entry per level");
    }

    @Test
    @DisplayName("a RESTRICTED call neither looks in nor writes to the semantic cache, an INTERNAL one still does")
    void restrictedSkipsTheSemanticCache() {
        Fixture f = new Fixture(List.of("stub-private"), Set.of(TaskClass.SUMMARY), 1_000_000);
        InvocationService vault = serviceAt(f, DataSensitivity.RESTRICTED);
        vault.invoke(TENANT, "key-sem-1", LedgerCompletenessTest.command("summarise the open breaks for account seven"));
        vault.invoke(TENANT, "key-sem-2", LedgerCompletenessTest.command("Summarise the open breaks for account seven!"));

        assertEquals(2, f.provider.calls, "a near-identical RESTRICTED question is a new call, not a similar one");
        assertTrue(f.gov.semantic.entries.isEmpty(), "nothing RESTRICTED was stored in the semantic cache");
        assertTrue(!f.gov.calls.contains("semantic"), "and it was never asked: " + f.gov.calls);

        InvocationService internal = serviceAt(f, DataSensitivity.INTERNAL);
        internal.invoke(TENANT, "key-sem-3", LedgerCompletenessTest.command("summarise the open items for account nine"));
        assertEquals(1, f.gov.semantic.entries.size(), "a lower level still uses the semantic cache");
    }
}

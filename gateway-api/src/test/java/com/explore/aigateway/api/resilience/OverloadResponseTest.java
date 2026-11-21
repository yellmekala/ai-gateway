// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.resilience;

import com.explore.aigateway.adapters.provider.stub.StubModelProvider;
import com.explore.aigateway.api.config.GatewayProperties;
import com.explore.aigateway.core.invocation.CompletionResult;
import com.explore.aigateway.core.invocation.ExecutionCertainty;
import com.explore.aigateway.core.invocation.InvocationStatus;
import com.explore.aigateway.core.invocation.Message;
import com.explore.aigateway.core.invocation.MessageRole;
import com.explore.aigateway.core.invocation.NormalizedCompletionRequest;
import com.explore.aigateway.core.invocation.TaskClass;
import com.explore.aigateway.core.provider.FailureClassification;
import com.explore.aigateway.core.provider.ModelProvider;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 4.9. When a model is saturated or its circuit is open, the gateway refuses immediately and
 * says so, classified NOT_SENT: nothing left the gateway, so retry and failover are safe. The breaker
 * counts by classification, so a contract failure does not open it.
 */
@DisplayName("Overload response and breaker accounting (plan 4.9)")
class OverloadResponseTest {

    private static GatewayProperties.Resilience config(int bulkhead, int minimumCalls) {
        return new GatewayProperties.Resilience(50, 4, minimumCalls, Duration.ofSeconds(30), bulkhead,
                Duration.ofMillis(20), 8);
    }

    private static NormalizedCompletionRequest request(String text) {
        return new NormalizedCompletionRequest(TaskClass.SUMMARY, "stub-echo", "stub-echo", null, null, null,
                List.of(new Message(MessageRole.USER, text)), null);
    }

    @Test
    @DisplayName("a full bulkhead refuses after the bounded wait, as NOT_SENT OVERLOADED")
    void fullBulkheadIsOverloaded() throws Exception {
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ModelProvider slow = new StubModelProvider() {
            @Override
            public CompletionResult complete(NormalizedCompletionRequest r) {
                inside.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return super.complete(r);
            }
        };
        ModelProvider guarded = new ModelGuards(config(1, 100)).guard(slow, "stub-echo");
        CompletableFuture<CompletionResult> holder = CompletableFuture.supplyAsync(() -> guarded.complete(request("a")));
        assertTrue(inside.await(5, TimeUnit.SECONDS));

        RuntimeException refused = assertThrows(RuntimeException.class, () -> guarded.complete(request("b")));
        FailureClassification c = guarded.classify(refused, ExecutionCertainty.UNKNOWN);
        assertEquals(InvocationStatus.NOT_SENT, c.status());
        assertEquals(ExecutionCertainty.NOT_EXECUTED, c.certainty());
        assertEquals(ModelGuards.OVERLOADED, c.reason());

        release.countDown();
        holder.get(5, TimeUnit.SECONDS);
    }

    @Test
    @DisplayName("an open circuit refuses without calling the provider, as NOT_SENT CIRCUIT_OPEN")
    void openCircuitRefuses() {
        ModelGuards guards = new ModelGuards(config(10, 100));
        guards.breaker("stub-echo").transitionToForcedOpenState();
        ModelProvider guarded = guards.guard(new StubModelProvider(), "stub-echo");

        RuntimeException refused = assertThrows(RuntimeException.class, () -> guarded.complete(request("x")));
        assertEquals(ModelGuards.CIRCUIT_OPEN, guarded.classify(refused, ExecutionCertainty.UNKNOWN).reason());
        assertEquals(CircuitBreaker.State.CLOSED, guards.state("stub-echo-b"), "per model, not per provider");
    }

    @Test
    @DisplayName("timeouts and rate limits open the breaker; contract failures do not")
    void breakerCountsByClassification() {
        ModelGuards guards = new ModelGuards(config(10, 4));
        ModelProvider guarded = guards.guard(new StubModelProvider(), "stub-echo");
        for (int i = 0; i < 4; i++) {
            assertThrows(RuntimeException.class, () -> guarded.complete(request("[[stub:fail=CONTRACT]] x")));
        }
        assertEquals(CircuitBreaker.State.CLOSED, guards.state("stub-echo"), "the model answered; badly, but it answered");

        for (int i = 0; i < 4; i++) {
            assertThrows(RuntimeException.class, () -> guarded.complete(request("[[stub:fail=UNKNOWN]] x")));
        }
        assertEquals(CircuitBreaker.State.OPEN, guards.state("stub-echo"));
    }
}

// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.provider;

import com.explore.aigateway.core.invocation.CompletionResult;
import com.explore.aigateway.core.invocation.ExecutionCertainty;
import com.explore.aigateway.core.invocation.InvocationStatus;
import com.explore.aigateway.core.invocation.NormalizedCompletionRequest;
import com.explore.aigateway.core.invocation.UsageSource;
import com.explore.aigateway.core.provider.Capability;
import com.explore.aigateway.core.provider.FailureClassification;
import com.explore.aigateway.core.provider.ModelProvider;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 3.1: what every provider adapter must do, whichever provider it speaks to.
 * <p>
 * ADR-10's success criterion is that a new provider needs an adapter, catalogue rows and a pass of
 * this suite, and nothing else. Each adapter supplies a way to arrange each scenario; the assertions
 * are shared, so two adapters cannot quietly mean different things by the same status.
 */
public abstract class ModelProviderContract {

    /** A marker that must never appear in an exception message, a reason or a toString. */
    protected static final String MARKER = "CONTRACT-MARKER-4111";

    public enum Scenario {
        /** Nothing reached the provider. */
        NOT_SENT(InvocationStatus.NOT_SENT, ExecutionCertainty.NOT_EXECUTED, true),
        /** The provider refused for now and said retrying is fine. */
        RATE_LIMITED(InvocationStatus.RETRYABLE_FAILURE, ExecutionCertainty.NOT_EXECUTED, true),
        /** The provider answered with something that is not a completion. */
        MALFORMED(InvocationStatus.PROVIDER_CONTRACT_FAILURE, ExecutionCertainty.EXECUTED, false),
        /** The request was sent and no answer came in time. */
        TIMEOUT_AFTER_SEND(InvocationStatus.UNKNOWN_OUTCOME, ExecutionCertainty.UNKNOWN, false);

        final InvocationStatus status;
        final ExecutionCertainty certainty;
        final boolean retry;

        Scenario(InvocationStatus status, ExecutionCertainty certainty, boolean retry) {
            this.status = status;
            this.certainty = certainty;
            this.retry = retry;
        }
    }

    public record Call(ModelProvider provider, NormalizedCompletionRequest request) {
    }

    /** A call that will succeed. {@code content} should end up in the user message. */
    protected abstract Call success(String content);

    /** A call that will fail in the given way. */
    protected abstract Call failing(Scenario scenario, String content);

    @Test
    @DisplayName("success: text, a provider reference, reported usage, EXECUTED")
    void success() {
        Call call = success("summarise " + MARKER);
        CompletionResult result = call.provider().complete(call.request());

        assertFalse(result.output().isBlank());
        assertNotNull(result.providerRequestRef());
        assertEquals(ExecutionCertainty.EXECUTED, result.certainty());
        assertNotNull(result.usage(), "this scenario reports usage");
        assertEquals(UsageSource.PROVIDER_REPORTED, result.usage().source());
        assertTrue(result.usage().inputTokens() > 0);
        assertFalse(result.toString().contains(MARKER));
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Scenario.class)
    @DisplayName("each failure classifies to its documented status and certainty")
    void failureClassification(Scenario scenario) {
        Call call = failing(scenario, "summarise " + MARKER);
        RuntimeException thrown = assertThrows(RuntimeException.class, () -> call.provider().complete(call.request()));

        FailureClassification c = call.provider().classify(thrown, ExecutionCertainty.UNKNOWN);
        assertEquals(scenario.status, c.status());
        assertEquals(scenario.certainty, c.certainty());
        assertEquals(scenario.retry, c.retryPermitted());
        assertFalse(String.valueOf(thrown.getMessage()).contains(MARKER), "no request text in the exception");
        assertFalse(c.reason().contains(MARKER), "no request text in the reason, which is logged");
    }

    @Test
    @DisplayName("an exception the adapter has never seen is not upgraded to NOT_EXECUTED")
    void unknownExceptionsStayUnknown() {
        Call call = success("x");
        FailureClassification c = call.provider().classify(new IllegalStateException("surprise"),
                ExecutionCertainty.UNKNOWN);
        assertEquals(InvocationStatus.UNKNOWN_OUTCOME, c.status());
        assertFalse(c.retryPermitted());
    }

    @Test
    @DisplayName("the adapter can serve chat")
    void chatCapability() {
        Call call = success("x");
        assertTrue(call.provider().capabilities(call.request().modelKey()).contains(Capability.CHAT));
    }
}

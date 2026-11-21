// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.provider.stub;

import com.explore.aigateway.adapters.provider.stub.StubModelProvider.StubProviderException;
import com.explore.aigateway.core.invocation.CompletionResult;
import com.explore.aigateway.core.invocation.ExecutionCertainty;
import com.explore.aigateway.core.invocation.InvocationStatus;
import com.explore.aigateway.core.invocation.Message;
import com.explore.aigateway.core.invocation.MessageRole;
import com.explore.aigateway.core.invocation.NormalizedCompletionRequest;
import com.explore.aigateway.core.invocation.TaskClass;
import com.explore.aigateway.core.invocation.UsageSource;
import com.explore.aigateway.core.provider.FailureClassification;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

@DisplayName("Stub adapter implements the full port (plan 1.3)")
class StubAdapterTest {

    private final StubModelProvider stub = new StubModelProvider();

    private static NormalizedCompletionRequest request(String content) {
        return new NormalizedCompletionRequest(TaskClass.SUMMARY, StubModelProvider.MODEL_KEY, StubModelProvider.MODEL_KEY, null, null, null,
                List.of(new Message(MessageRole.USER, content)), null);
    }

    @Test
    @DisplayName("deterministic output that never repeats the prompt")
    void deterministicAndNoEcho() {
        CompletionResult a = stub.complete(request("summarise the quarterly variance report"));
        CompletionResult b = stub.complete(request("summarise the quarterly variance report"));

        assertEquals(a.output(), b.output());
        assertFalse(a.output().contains("variance"));
        assertEquals(5, a.usage().inputTokens());
        assertEquals(UsageSource.PROVIDER_REPORTED, a.usage().source());
        assertEquals(ExecutionCertainty.EXECUTED, a.certainty());
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource({
            "NOT_SENT, NOT_SENT, NOT_EXECUTED, true",
            "RETRYABLE, RETRYABLE_FAILURE, NOT_EXECUTED, true",
            "CONTRACT, PROVIDER_CONTRACT_FAILURE, EXECUTED, false",
            "UNKNOWN, UNKNOWN_OUTCOME, UNKNOWN, false"
    })
    @DisplayName("each injected failure classifies to its documented status")
    void classification(String mode, InvocationStatus status, ExecutionCertainty certainty, boolean retry) {
        StubProviderException thrown = assertThrows(StubProviderException.class,
                () -> stub.complete(request("[[stub:fail=" + mode + "]] anything")));

        FailureClassification c = stub.classify(thrown, ExecutionCertainty.UNKNOWN);
        assertEquals(status, c.status());
        assertEquals(certainty, c.certainty());
        assertEquals(retry, c.retryPermitted());
    }

    @Test
    @DisplayName("a foreign exception is never upgraded to NOT_EXECUTED without evidence")
    void foreignExceptionStaysUnknown() {
        FailureClassification c = stub.classify(new RuntimeException("boom"), ExecutionCertainty.UNKNOWN);
        assertEquals(InvocationStatus.UNKNOWN_OUTCOME, c.status());
    }
}

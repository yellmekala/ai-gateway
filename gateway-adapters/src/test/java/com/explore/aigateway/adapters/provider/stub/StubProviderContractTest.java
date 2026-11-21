// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.provider.stub;

import com.explore.aigateway.adapters.provider.ModelProviderContract;
import com.explore.aigateway.core.invocation.Message;
import com.explore.aigateway.core.invocation.MessageRole;
import com.explore.aigateway.core.invocation.NormalizedCompletionRequest;
import com.explore.aigateway.core.invocation.TaskClass;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The stub passes the same contract as a real adapter, so tests built on it mean the same thing. */
@DisplayName("Stub adapter: provider contract (plan 3.1)")
class StubProviderContractTest extends ModelProviderContract {

    private final StubModelProvider stub = new StubModelProvider();

    private static NormalizedCompletionRequest request(String modelKey, String content) {
        return new NormalizedCompletionRequest(TaskClass.SUMMARY, modelKey, modelKey, null, null, null,
                List.of(new Message(MessageRole.USER, content)), null);
    }

    @Override
    protected Call success(String content) {
        return new Call(stub, request(StubModelProvider.MODEL_KEY, content));
    }

    @Override
    protected Call failing(Scenario scenario, String content) {
        String mode = switch (scenario) {
            case NOT_SENT -> "NOT_SENT";
            case RATE_LIMITED -> "RETRYABLE";
            case MALFORMED -> "CONTRACT";
            case TIMEOUT_AFTER_SEND -> "UNKNOWN";
        };
        return new Call(stub, request(StubModelProvider.MODEL_KEY, "[[stub:fail=" + mode + "]] " + content));
    }

    @Test
    @DisplayName("a model-scoped directive fails only the named model")
    void modelScopedDirective() {
        String content = "[[stub:fail=NOT_SENT:stub-echo]] hello";
        assertThrows(RuntimeException.class, () -> stub.complete(request("stub-echo", content)));
        assertDoesNotThrow(() -> stub.complete(request("stub-echo-b", content)));
    }

    @Test
    @DisplayName("a reply directive makes its text the whole answer (the scripted judge of 14.1)")
    void replyDirective() {
        String content = "grade this [[stub:reply=SCORES relevance=4 faithfulness=5 format=3]]";
        org.junit.jupiter.api.Assertions.assertEquals("SCORES relevance=4 faithfulness=5 format=3",
                stub.complete(request("stub-echo", content)).output());
        org.junit.jupiter.api.Assertions.assertTrue(
                stub.complete(request("stub-echo", "plain")).output().startsWith("Stub response"));
    }
}

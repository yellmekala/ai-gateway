// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.provider;

import com.explore.aigateway.core.invocation.CompletionResult;
import com.explore.aigateway.core.invocation.ExecutionCertainty;
import com.explore.aigateway.core.invocation.FinishReason;
import com.explore.aigateway.core.invocation.InvocationStatus;
import com.explore.aigateway.core.invocation.Message;
import com.explore.aigateway.core.invocation.MessageRole;
import com.explore.aigateway.core.invocation.NormalizedCompletionRequest;
import com.explore.aigateway.core.invocation.TaskClass;
import com.explore.aigateway.core.invocation.UsageReport;
import com.explore.aigateway.core.invocation.UsageSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Plan 3.5: the failure policy, and the executor that obeys it. */
@DisplayName("Failure classification with ExecutionCertainty (plan 3.5)")
class FailureClassificationTest {

    @Nested
    @DisplayName("classifier")
    class Classifier {

        @ParameterizedTest(name = "HTTP {0} {1} -> {2}")
        @CsvSource(nullValues = "-", value = {
                "429, -,                  RETRYABLE_FAILURE,         NOT_EXECUTED, true",
                "429, insufficient_quota, PROVIDER_CONTRACT_FAILURE, NOT_EXECUTED, false",
                "408, -,                  RETRYABLE_FAILURE,         NOT_EXECUTED, true",
                "500, -,                  RETRYABLE_FAILURE,         NOT_EXECUTED, true",
                "503, -,                  RETRYABLE_FAILURE,         NOT_EXECUTED, true",
                "502, -,                  UNKNOWN_OUTCOME,           UNKNOWN,      false",
                "504, -,                  UNKNOWN_OUTCOME,           UNKNOWN,      false",
                "524, -,                  UNKNOWN_OUTCOME,           UNKNOWN,      false",
                "400, context_length_exceeded, PROVIDER_CONTRACT_FAILURE, NOT_EXECUTED, false",
                "401, invalid_api_key,    PROVIDER_CONTRACT_FAILURE, NOT_EXECUTED, false",
                "404, model_not_found,    PROVIDER_CONTRACT_FAILURE, NOT_EXECUTED, false"
        })
        void httpStatuses(int status, String code, InvocationStatus expected, ExecutionCertainty certainty,
                          boolean retry) {
            FailureClassification c = FailureClassifier.classify(new ProviderFailure.HttpStatus(status, code),
                    ExecutionCertainty.UNKNOWN);
            assertEquals(expected, c.status());
            assertEquals(certainty, c.certainty());
            assertEquals(retry, c.retryPermitted());
        }

        @Test
        @DisplayName("transport failures: before send may retry, after send never")
        void transport() {
            FailureClassification refused = FailureClassifier.classify(
                    new ProviderFailure.ConnectionFailed("ConnectException"), ExecutionCertainty.UNKNOWN);
            FailureClassification timeout = FailureClassifier.classify(
                    new ProviderFailure.TimedOutAfterSend("HttpTimeoutException"), ExecutionCertainty.UNKNOWN);
            FailureClassification reset = FailureClassifier.classify(
                    new ProviderFailure.ConnectionLostAfterSend("SocketException"), ExecutionCertainty.UNKNOWN);

            assertEquals(InvocationStatus.NOT_SENT, refused.status());
            assertTrue(refused.retryPermitted());
            assertEquals(InvocationStatus.UNKNOWN_OUTCOME, timeout.status());
            assertFalse(timeout.retryPermitted());
            assertEquals(InvocationStatus.UNKNOWN_OUTCOME, reset.status());
        }

        @Test
        @DisplayName("a malformed answer means the provider ran it")
        void malformed() {
            FailureClassification c = FailureClassifier.classify(new ProviderFailure.MalformedResponse("no choices"),
                    ExecutionCertainty.UNKNOWN);
            assertEquals(InvocationStatus.PROVIDER_CONTRACT_FAILURE, c.status());
            assertEquals(ExecutionCertainty.EXECUTED, c.certainty());
            assertFalse(c.retryPermitted());
        }

        @Test
        @DisplayName("an unrecognised failure never widens UNKNOWN to NOT_EXECUTED")
        void neverWidens() {
            assertEquals(InvocationStatus.UNKNOWN_OUTCOME, FailureClassifier.classify(
                    new ProviderFailure.Unrecognised("IllegalStateException"), ExecutionCertainty.UNKNOWN).status());
            assertEquals(InvocationStatus.NOT_SENT, FailureClassifier.classify(
                    new ProviderFailure.Unrecognised("IllegalStateException"), ExecutionCertainty.NOT_EXECUTED).status());
        }
    }

    @Nested
    @DisplayName("executor")
    class Executor {

        private final List<Duration> sleeps = new ArrayList<>();
        private final ProviderExecutor executor = new ProviderExecutor(
                new ProviderExecutor.RetryPolicy(3, Duration.ofMillis(10)), sleeps::add);

        private final NormalizedCompletionRequest request = new NormalizedCompletionRequest(TaskClass.SUMMARY, "m",
                "m", null, null, null, List.of(new Message(MessageRole.USER, "x")), null);

        @Test
        @DisplayName("a post-send timeout is attempted once, however many attempts are allowed")
        void unknownIsNeverRetried() {
            Scripted provider = new Scripted(new ProviderFailure.TimedOutAfterSend("t"), null);
            ProviderExecutor.Outcome outcome = executor.execute(provider, request);

            assertEquals(1, provider.calls, "ADR-12: one send, one possible charge");
            ProviderExecutor.Outcome.Failed failed = assertInstanceOf(ProviderExecutor.Outcome.Failed.class, outcome);
            assertEquals(InvocationStatus.UNKNOWN_OUTCOME, failed.classification().status());
            assertTrue(sleeps.isEmpty());
        }

        @Test
        @DisplayName("not-sent and retryable failures are retried, with growing backoff, then succeed")
        void retryableIsRetried() {
            Scripted provider = new Scripted(new ProviderFailure.ConnectionFailed("c"),
                    new ProviderFailure.HttpStatus(429, null), null);
            ProviderExecutor.Outcome outcome = executor.execute(provider, request);

            assertEquals(3, provider.calls);
            assertInstanceOf(ProviderExecutor.Outcome.Succeeded.class, outcome);
            assertEquals(3, outcome.attempts());
            assertEquals(List.of(Duration.ofMillis(10), Duration.ofMillis(20)), sleeps);
        }

        @Test
        @DisplayName("attempts stop at the limit and the last classification is returned")
        void boundedAttempts() {
            Scripted provider = new Scripted(new ProviderFailure.HttpStatus(503, null),
                    new ProviderFailure.HttpStatus(503, null), new ProviderFailure.HttpStatus(503, null), null);
            ProviderExecutor.Outcome outcome = executor.execute(provider, request);

            assertEquals(3, provider.calls);
            assertEquals(InvocationStatus.RETRYABLE_FAILURE,
                    ((ProviderExecutor.Outcome.Failed) outcome).classification().status());
        }

        @Test
        @DisplayName("a retry that ends in a timeout stops there")
        void retryThenUnknownStops() {
            Scripted provider = new Scripted(new ProviderFailure.HttpStatus(429, null),
                    new ProviderFailure.TimedOutAfterSend("t"), null);
            executor.execute(provider, request);
            assertEquals(2, provider.calls);
        }
    }

    /** Fails with the scripted failures in order; a null entry means succeed. */
    private static final class Scripted implements ModelProvider {
        private final Deque<Object> script = new ArrayDeque<>();
        int calls;

        Scripted(Object... steps) {
            for (Object step : steps) {
                script.add(step == null ? "ok" : step);
            }
        }

        @Override
        public ProviderId id() {
            return ProviderId.STUB;
        }

        @Override
        public Set<Capability> capabilities(String modelKey) {
            return Set.of(Capability.CHAT);
        }

        @Override
        public CompletionResult complete(NormalizedCompletionRequest request) {
            calls++;
            Object next = script.poll();
            if (next instanceof ProviderFailure failure) {
                throw new ScriptedFailure(failure);
            }
            return new CompletionResult("ok", FinishReason.STOP, new UsageReport(1, 1, 0, UsageSource.PROVIDER_REPORTED),
                    "ref", ExecutionCertainty.EXECUTED);
        }

        @Override
        public void stream(NormalizedCompletionRequest request, StreamListener listener) {
            throw new UnsupportedOperationException();
        }

        @Override
        public FailureClassification classify(Throwable failure, ExecutionCertainty certainty) {
            return FailureClassifier.classify(((ScriptedFailure) failure).failure, certainty);
        }
    }

    private static final class ScriptedFailure extends RuntimeException {
        final ProviderFailure failure;

        ScriptedFailure(ProviderFailure failure) {
            super(failure.detail());
            this.failure = failure;
        }
    }
}

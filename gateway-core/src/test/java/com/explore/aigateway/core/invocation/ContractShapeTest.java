// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.invocation;

import com.explore.aigateway.core.invocation.ExecutionCertainty;
import com.explore.aigateway.core.provider.FailureClassification;
import com.explore.aigateway.core.tenant.TenantContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("Normalized contracts (plan 1.1)")
class ContractShapeTest {

    private static final String SECRET = "account 4111-1111-1111-1111 please";

    @Test
    @DisplayName("toString never carries prompt or response text")
    void toStringIsRedacted() {
        Message message = new Message(MessageRole.USER, SECRET);
        NormalizedCompletionRequest request = new NormalizedCompletionRequest(
                TaskClass.SUMMARY, "stub-echo", "stub-echo", null, null, null, List.of(message), null);
        CompletionResult result = new CompletionResult(SECRET, FinishReason.STOP,
                new UsageReport(3, 2, 0, UsageSource.PROVIDER_REPORTED), "ref-1", ExecutionCertainty.EXECUTED);

        assertFalse(message.toString().contains("4111"));
        assertFalse(request.toString().contains("4111"));
        assertFalse(result.toString().contains("4111"));
    }

    @Test
    @DisplayName("tenant context refuses to exist without a tenant")
    void tenantIsMandatory() {
        assertThrows(IllegalArgumentException.class, () -> new TenantContext(" ", "user-1", Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new TenantContext(null, "user-1", Set.of()));
    }

    @Test
    @DisplayName("a request with no messages is rejected at construction")
    void requestNeedsMessages() {
        assertThrows(IllegalArgumentException.class, () -> new NormalizedCompletionRequest(
                TaskClass.SUMMARY, "stub-echo", "stub-echo", null, null, null, List.of(), null));
    }

    @Test
    @DisplayName("fingerprint is stable, and length-prefixing prevents boundary collisions")
    void fingerprintProperties() {
        List<Message> ab = List.of(new Message(MessageRole.USER, "ab"), new Message(MessageRole.USER, "c"));
        List<Message> a = List.of(new Message(MessageRole.USER, "a"), new Message(MessageRole.USER, "bc"));

        assertEquals(RequestFingerprint.of(TaskClass.SUMMARY, ab, null),
                RequestFingerprint.of(TaskClass.SUMMARY, ab, GenerationSettings.DEFAULTS));
        assertNotEquals(RequestFingerprint.of(TaskClass.SUMMARY, ab, null),
                RequestFingerprint.of(TaskClass.SUMMARY, a, null));
        assertEquals(64, RequestFingerprint.of(TaskClass.SUMMARY, ab, null).length());
    }

    @Test
    @DisplayName("0.70 and 0.7 temperature are the same request")
    void decimalScaleDoesNotChangeFingerprint() {
        List<Message> m = List.of(new Message(MessageRole.USER, "hi"));
        var s1 = new GenerationSettings(new BigDecimal("0.70"), null, null, null, null);
        var s2 = new GenerationSettings(new BigDecimal("0.7"), null, null, null, null);
        assertEquals(RequestFingerprint.of(TaskClass.SUMMARY, m, s1), RequestFingerprint.of(TaskClass.SUMMARY, m, s2));
    }

    @Test
    @DisplayName("only NOT_SENT and RETRYABLE_FAILURE permit retry; UNKNOWN_OUTCOME never does")
    void retryPermission() {
        assertTrue(FailureClassification.notSent("refused").retryPermitted());
        assertFalse(FailureClassification.unknownOutcome("read timeout").retryPermitted());
        assertThrows(IllegalArgumentException.class, () -> new FailureClassification(
                com.explore.aigateway.core.invocation.InvocationStatus.UNKNOWN_OUTCOME,
                ExecutionCertainty.NOT_EXECUTED, "contradiction"));
        assertThrows(IllegalArgumentException.class, () -> new FailureClassification(
                InvocationStatus.OK, ExecutionCertainty.EXECUTED, "not a failure"));
    }
}

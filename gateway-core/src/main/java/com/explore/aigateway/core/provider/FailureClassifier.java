// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.provider;

import com.explore.aigateway.core.invocation.ExecutionCertainty;
import com.explore.aigateway.core.invocation.InvocationStatus;

import java.util.Set;

/**
 * The failure policy of TDD section 5.1, as code.
 * <p>
 * The one rule everything else serves: certainty is only narrowed on evidence. A failure the adapter
 * cannot place keeps whatever certainty the caller started with, and the caller starts with UNKNOWN
 * once a send was attempted. So a surprise exception after send becomes {@code UNKNOWN_OUTCOME},
 * never {@code NOT_SENT}, and is never retried.
 * <p>
 * HTTP statuses, where providers and the proxies in front of them differ in what they promise:
 * <ul>
 *   <li>429, 408, 500, 503: retryable. The provider refused or failed the request and documents these
 *       as safe to retry. A 429 for an exhausted quota is not: retrying cannot help.</li>
 *   <li>502, 504 and any other 5xx: unknown. These usually come from an intermediary that gave up
 *       waiting; the model behind it may still have run the call.</li>
 *   <li>Other 4xx: the provider rejected the request without running it. Not retryable, because the
 *       same request will be rejected again.</li>
 * </ul>
 */
public final class FailureClassifier {

    private static final Set<Integer> RETRYABLE_STATUSES = Set.of(408, 429, 500, 503);
    private static final Set<String> NON_RETRYABLE_429_CODES = Set.of("insufficient_quota");

    private FailureClassifier() {
    }

    public static FailureClassification classify(ProviderFailure failure, ExecutionCertainty known) {
        return switch (failure) {
            case ProviderFailure.ConnectionFailed f -> FailureClassification.notSent("connection failed: " + f.detail());
            case ProviderFailure.RequestNotExpressible f -> new FailureClassification(
                    InvocationStatus.PROVIDER_CONTRACT_FAILURE, ExecutionCertainty.NOT_EXECUTED,
                    "request not expressible: " + f.detail());
            case ProviderFailure.TimedOutAfterSend f ->
                    FailureClassification.unknownOutcome("timed out after send: " + f.detail());
            case ProviderFailure.ConnectionLostAfterSend f ->
                    FailureClassification.unknownOutcome("connection lost after send: " + f.detail());
            case ProviderFailure.MalformedResponse f -> new FailureClassification(
                    InvocationStatus.PROVIDER_CONTRACT_FAILURE, ExecutionCertainty.EXECUTED,
                    "malformed response: " + f.detail());
            case ProviderFailure.HttpStatus f -> fromStatus(f);
            case ProviderFailure.Unrecognised f -> known == ExecutionCertainty.NOT_EXECUTED
                    ? FailureClassification.notSent("unrecognised before send: " + f.detail())
                    : FailureClassification.unknownOutcome("unrecognised: " + f.detail());
        };
    }

    private static FailureClassification fromStatus(ProviderFailure.HttpStatus f) {
        int status = f.status();
        if (status == 429 && f.providerCode() != null && NON_RETRYABLE_429_CODES.contains(f.providerCode())) {
            return rejected(f);
        }
        if (RETRYABLE_STATUSES.contains(status)) {
            return new FailureClassification(InvocationStatus.RETRYABLE_FAILURE, ExecutionCertainty.NOT_EXECUTED,
                    "provider asked for a retry: " + f.detail());
        }
        if (status >= 500) {
            return FailureClassification.unknownOutcome("upstream error after send: " + f.detail());
        }
        return rejected(f);
    }

    private static FailureClassification rejected(ProviderFailure.HttpStatus f) {
        return new FailureClassification(InvocationStatus.PROVIDER_CONTRACT_FAILURE, ExecutionCertainty.NOT_EXECUTED,
                "provider rejected the request: " + f.detail());
    }
}

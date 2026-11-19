// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.provider;

import com.explore.aigateway.core.invocation.CompletionResult;
import com.explore.aigateway.core.invocation.ExecutionCertainty;
import com.explore.aigateway.core.invocation.NormalizedCompletionRequest;

import java.util.Set;

/**
 * The port every provider adapter implements.
 * <p>
 * Adapters translate at the edge and nowhere else. Success criterion, declared before the second
 * provider exists: adding one needs a new adapter, capability and pricing metadata, and passing
 * contract tests. Any change to this interface or to a caller is an abstraction leak and is
 * recorded under ADR-15, not refactored away quietly.
 */
public interface ModelProvider {

    ProviderId id();

    Set<Capability> capabilities(String modelKey);

    CompletionResult complete(NormalizedCompletionRequest request);

    void stream(NormalizedCompletionRequest request, StreamListener listener);

    /**
     * Classify a failure. {@code certainty} is what the caller knows about whether the request was
     * sent; the adapter may narrow it using what it knows about the exception, never widen it from
     * UNKNOWN to NOT_EXECUTED without evidence.
     */
    FailureClassification classify(Throwable failure, ExecutionCertainty certainty);
}

// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.provider;

/**
 * What went wrong with a provider call, in transport-neutral terms.
 * <p>
 * Adapters translate their own exceptions into one of these at the edge; {@link FailureClassifier}
 * turns it into a status. The split keeps the decision that matters (did the request leave this
 * process?) in one tested place, while each adapter only has to recognise its own exception types.
 * {@code detail} is an exception type name or a short code, never a message: exception messages can
 * carry URLs, response bodies or, through a careless provider, the prompt.
 */
public sealed interface ProviderFailure {

    String detail();

    /** DNS, connection refused, connect timeout, TLS handshake: the request never left. */
    record ConnectionFailed(String detail) implements ProviderFailure {
    }

    /** The request could not be expressed for this provider, so it was never sent. */
    record RequestNotExpressible(String detail) implements ProviderFailure {
    }

    /** No response in time after the request was sent. The provider may have run it. */
    record TimedOutAfterSend(String detail) implements ProviderFailure {
    }

    /** The connection broke after sending, before a complete response arrived. */
    record ConnectionLostAfterSend(String detail) implements ProviderFailure {
    }

    /** The provider answered with an error status. {@code providerCode} is its error code, if any. */
    record HttpStatus(int status, String providerCode) implements ProviderFailure {
        @Override
        public String detail() {
            return providerCode == null ? "HTTP " + status : "HTTP " + status + " " + providerCode;
        }
    }

    /** The provider answered, and the answer does not fit the contract. */
    record MalformedResponse(String detail) implements ProviderFailure {
    }

    /** Nothing the adapter recognises. Classified using only what the caller already knew. */
    record Unrecognised(String detail) implements ProviderFailure {
    }
}

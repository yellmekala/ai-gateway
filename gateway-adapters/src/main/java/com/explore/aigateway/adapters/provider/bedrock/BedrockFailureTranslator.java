// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.provider.bedrock;

import com.explore.aigateway.core.provider.ProviderFailure;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.exception.ApiCallAttemptTimeoutException;
import software.amazon.awssdk.core.exception.ApiCallTimeoutException;
import software.amazon.awssdk.services.bedrockruntime.model.ModelTimeoutException;

import javax.net.ssl.SSLHandshakeException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;

/**
 * Turns what the AWS SDK threw into a {@link ProviderFailure}, searching the cause chain as the OpenAI translator does.
 * <p>
 * Differences from OpenAI, each one recorded under ADR-15 as a fact about this provider, not hidden:
 * <ul>
 *   <li><b>{@code ModelTimeoutException} (HTTP 408) is "after send".</b> The core reads 408 as a retryable refusal,
 *       which is what a request timeout means at an HTTP proxy. Bedrock uses it for "the model took too long to
 *       process", so the model was running. Translated to {@code TimedOutAfterSend} here, which holds the outcome
 *       as unknown instead of re-sending it.</li>
 *   <li><b>A connect timeout cannot be told from a read timeout.</b> The URL-connection client throws
 *       {@code SocketTimeoutException} for both. A timeout is therefore treated as after send: the safe side, at the
 *       price of not retrying a slow connect. Refused connections, DNS failures and TLS handshakes are still
 *       distinguishable and still {@code NOT_SENT}.</li>
 *   <li>The SDK's own call timeouts ({@code ApiCallTimeoutException}, {@code ApiCallAttemptTimeoutException}) fire
 *       after the request was handed to the client: after send.</li>
 * </ul>
 * A service error carries its HTTP status and the AWS error code (for example {@code ThrottlingException}); its
 * message is never read. Only type names and codes leave this class.
 */
final class BedrockFailureTranslator {

    private BedrockFailureTranslator() {
    }

    static ProviderFailure translate(Throwable failure) {
        List<Throwable> chain = chain(failure);
        for (Throwable t : chain) {
            if (t instanceof BedrockResponseException) {
                return new ProviderFailure.MalformedResponse(t.getMessage());
            }
            if (t instanceof BedrockRequestNotExpressibleException) {
                return new ProviderFailure.RequestNotExpressible(t.getMessage());
            }
            if (t instanceof ModelTimeoutException) {
                return new ProviderFailure.TimedOutAfterSend("ModelTimeoutException");
            }
            if (t instanceof AwsServiceException service) {
                String code = service.awsErrorDetails() == null ? null : service.awsErrorDetails().errorCode();
                return new ProviderFailure.HttpStatus(service.statusCode(), code);
            }
        }
        for (Throwable t : chain) {
            if (t instanceof ConnectException || t instanceof UnknownHostException
                    || t instanceof NoRouteToHostException || t instanceof SSLHandshakeException) {
                return new ProviderFailure.ConnectionFailed(name(t));
            }
        }
        for (Throwable t : chain) {
            if (t instanceof SocketTimeoutException || t instanceof ApiCallTimeoutException
                    || t instanceof ApiCallAttemptTimeoutException) {
                return new ProviderFailure.TimedOutAfterSend(name(t));
            }
        }
        for (Throwable t : chain) {
            // The SDK shades Jackson, so the parser's exception is matched by name, not by type.
            if (t.getClass().getName().endsWith("JsonParseException")
                    || t.getClass().getName().endsWith("JsonProcessingException")) {
                return new ProviderFailure.MalformedResponse("unparseable body (" + name(t) + ")");
            }
        }
        for (Throwable t : chain) {
            if (t instanceof IOException) {
                return new ProviderFailure.ConnectionLostAfterSend(name(t));
            }
        }
        return new ProviderFailure.Unrecognised(name(failure));
    }

    private static List<Throwable> chain(Throwable failure) {
        List<Throwable> chain = new ArrayList<>();
        for (Throwable t = failure; t != null && !chain.contains(t) && chain.size() < 16; t = t.getCause()) {
            chain.add(t);
        }
        return chain;
    }

    private static String name(Throwable t) {
        return t.getClass().getSimpleName();
    }
}

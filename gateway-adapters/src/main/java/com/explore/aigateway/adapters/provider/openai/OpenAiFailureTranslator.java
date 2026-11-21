// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.provider.openai;

import com.explore.aigateway.core.provider.ProviderFailure;
import com.fasterxml.jackson.core.JsonProcessingException;

import javax.net.ssl.SSLHandshakeException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.ArrayList;
import java.util.List;

/**
 * Turns whatever the HTTP stack threw into a {@link ProviderFailure}.
 * <p>
 * RestClient wraps transport errors in {@code ResourceAccessException}, so the whole cause chain is
 * searched, in a fixed order of precedence:
 * <ol>
 *   <li>this adapter's own typed exceptions;</li>
 *   <li>failures that can only happen before the request is written: DNS, refused, no route, connect
 *       timeout, TLS handshake. {@code HttpConnectTimeoutException} is a subclass of
 *       {@code HttpTimeoutException}, which is why connect failures are checked before timeouts;</li>
 *   <li>timeouts, which happen after the send;</li>
 *   <li>a body the JSON parser could not read: the provider answered, so it ran the call;</li>
 *   <li>any other I/O failure, which this adapter cannot place before the send, so it is treated as
 *       after it.</li>
 * </ol>
 * Only type names leave this class, never exception messages.
 */
final class OpenAiFailureTranslator {

    private OpenAiFailureTranslator() {
    }

    static ProviderFailure translate(Throwable failure) {
        List<Throwable> chain = chain(failure);
        for (Throwable t : chain) {
            if (t instanceof ProviderHttpException http) {
                return new ProviderFailure.HttpStatus(http.status(), http.providerCode());
            }
            if (t instanceof ProviderResponseException) {
                return new ProviderFailure.MalformedResponse(t.getMessage());
            }
            if (t instanceof RequestNotExpressibleException) {
                return new ProviderFailure.RequestNotExpressible(t.getMessage());
            }
        }
        for (Throwable t : chain) {
            if (t instanceof ConnectException || t instanceof UnknownHostException
                    || t instanceof NoRouteToHostException || t instanceof HttpConnectTimeoutException
                    || t instanceof SSLHandshakeException) {
                return new ProviderFailure.ConnectionFailed(name(t));
            }
        }
        for (Throwable t : chain) {
            if (t instanceof HttpTimeoutException || t instanceof SocketTimeoutException) {
                return new ProviderFailure.TimedOutAfterSend(name(t));
            }
        }
        for (Throwable t : chain) {
            if (t instanceof JsonProcessingException) {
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

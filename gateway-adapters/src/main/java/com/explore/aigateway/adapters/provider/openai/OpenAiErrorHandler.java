// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.provider.openai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.web.client.ResponseErrorHandler;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.util.regex.Pattern;

/**
 * Replaces Spring AI's default error handler, which puts the whole response body into the exception
 * message ({@code "429 - {body}"}). That message then travels into logs, and the status is only
 * recoverable by parsing a string.
 * <p>
 * This one reads at most {@link #MAX_BODY} bytes, extracts {@code error.code} (or {@code error.type})
 * if it is a short identifier, and throws a typed {@link ProviderHttpException}. The body itself goes
 * nowhere.
 */
class OpenAiErrorHandler implements ResponseErrorHandler {

    static final int MAX_BODY = 8192;
    private static final Pattern SAFE_CODE = Pattern.compile("[a-z0-9_.-]{1,64}");
    private static final ObjectMapper JSON = new ObjectMapper();

    @Override
    public boolean hasError(ClientHttpResponse response) throws IOException {
        return response.getStatusCode().isError();
    }

    @Override
    public void handleError(URI url, HttpMethod method, ClientHttpResponse response) throws IOException {
        handleError(response);
    }

    /** Still abstract on Spring Framework 6.2, so it is implemented as well as the URI-aware variant. */
    @Override
    @SuppressWarnings("removal")
    public void handleError(ClientHttpResponse response) throws IOException {
        throw new ProviderHttpException(response.getStatusCode().value(), errorCode(response));
    }

    private static String errorCode(ClientHttpResponse response) {
        try (InputStream body = response.getBody()) {
            return errorCode(body);
        } catch (IOException | RuntimeException unreadable) {
            return null;
        }
    }

    /** At most {@link #MAX_BODY} bytes are read, the code is returned if it is a short identifier, the rest is dropped. */
    static String errorCode(InputStream body) {
        try {
            byte[] bytes = body.readNBytes(MAX_BODY);
            JsonNode error = JSON.readTree(bytes).path("error");
            for (String field : new String[]{"code", "type"}) {
                String value = error.path(field).asText(null);
                if (value != null && SAFE_CODE.matcher(value).matches()) {
                    return value;
                }
            }
        } catch (IOException | RuntimeException unreadable) {
            // No code is fine; the status alone is enough to classify.
        }
        return null;
    }
}

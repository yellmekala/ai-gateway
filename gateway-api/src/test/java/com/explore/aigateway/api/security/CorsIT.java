// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.security;

import com.explore.aigateway.api.support.AbstractApiIT;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Phase 9: the console's origin may call the API from a browser; any other origin may not. */
@DisplayName("CORS for the console origin only")
class CorsIT extends AbstractApiIT {

    private HttpResponse<String> preflight(String origin, String method) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/invocations"))
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                .header("Origin", origin)
                .header("Access-Control-Request-Method", method)
                .header("Access-Control-Request-Headers", "authorization")
                .build();
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
    }

    @Test
    @DisplayName("the configured origin gets a preflight answer; credentials are not allowed")
    void consoleOriginAllowed() throws Exception {
        HttpResponse<String> r = preflight(CONSOLE_ORIGIN, "GET");
        assertEquals(200, r.statusCode());
        assertEquals(CONSOLE_ORIGIN, r.headers().firstValue("access-control-allow-origin").orElse(""));
        assertFalse(r.headers().firstValue("access-control-allow-credentials").isPresent(), "bearer tokens, not cookies");
    }

    @Test
    @DisplayName("another origin is refused, and gets no CORS headers")
    void otherOriginRefused() throws Exception {
        HttpResponse<String> r = preflight("http://evil.example", "GET");
        assertEquals(403, r.statusCode());
        assertTrue(r.headers().firstValue("access-control-allow-origin").isEmpty());
    }

    @Test
    @DisplayName("a method outside the list is refused even for the console origin")
    void methodOutsideListRefused() throws Exception {
        assertEquals(403, preflight(CONSOLE_ORIGIN, "PATCH").statusCode());
    }
}

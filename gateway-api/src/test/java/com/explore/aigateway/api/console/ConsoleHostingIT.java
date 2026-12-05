// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.console;

import com.explore.aigateway.api.support.AbstractApiIT;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Same-origin console hosting: public static assets and SPA routes, while the API and actuator stay protected. */
@DisplayName("Console is served same-origin without shadowing the API")
class ConsoleHostingIT extends AbstractApiIT {

    private HttpResponse<String> get(String path) throws Exception {
        return HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    @DisplayName("/, an asset and the runtime config are served anonymously")
    void rootAssetAndConfig() throws Exception {
        assertTrue(get("/").body().contains("console-test-index"));
        assertEquals(200, get("/assets/app.js").statusCode());
        HttpResponse<String> cfg = get("/console-config.js");
        assertEquals(200, cfg.statusCode());
        assertTrue(cfg.body().startsWith("window.__CONSOLE_CONFIG__="));
    }

    @Test
    @DisplayName("a console deep link gets index.html")
    void deepLink() throws Exception {
        HttpResponse<String> r = get("/console/audit/ledger");
        assertEquals(200, r.statusCode());
        assertTrue(r.body().contains("console-test-index"));
        assertTrue(get("/callback?code=x&state=y").body().contains("console-test-index"));
    }

    @Test
    @DisplayName("API and unknown paths are not shadowed: 401 without a token, no index.html")
    void apiStillProtected() throws Exception {
        for (String p : new String[] {"/api/v1/invocations", "/api/v1/usage", "/api/v1/admin/outbox", "/api/v1/audit/ledger",
                "/v1/chat/completions", "/actuator/env", "/something-else"}) {
            HttpResponse<String> r = get(p);
            assertTrue(r.statusCode() == 401 || r.statusCode() == 403 || r.statusCode() == 404, p + " -> " + r.statusCode());
            assertTrue(!r.body().contains("console-test-index"), p + " must not return the console");
        }
        assertEquals(401, get("/api/v1/invocations").statusCode());
    }
}

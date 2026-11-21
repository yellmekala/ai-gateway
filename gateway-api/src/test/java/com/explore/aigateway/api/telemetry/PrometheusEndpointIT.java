// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.telemetry;

import com.explore.aigateway.api.support.AbstractApiIT;
import com.explore.aigateway.api.support.TestTokens;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.test.context.TestPropertySource;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 10.1. Metrics are served on the management port and nowhere else. This test starts its own context with a
 * management port (the shared one has none, as the base tests and the probe test expect), then checks both ports.
 */
// Spring Boot turns metric export off inside tests; this context needs the Prometheus registry to be real.
@AutoConfigureObservability
@TestPropertySource(properties = "management.server.port=0")
@DisplayName("Prometheus metrics are on the management port only (10.1)")
class PrometheusEndpointIT extends AbstractApiIT {

    @LocalManagementPort
    int managementPort;

    private static HttpResponse<String> fetch(int port, String path, String token) throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET();
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    @DisplayName("the management port serves the gateway's series without a token; the API port refuses, even with one")
    void managementPortOnly() throws Exception {
        String tenant = "tenant-prom-" + UUID.randomUUID().toString().substring(0, 8);
        String token = TestTokens.consumer(tenant);
        assertEquals("OK", chat(token, "key-" + UUID.randomUUID(), chatBody("scrape me " + UUID.randomUUID())).text("status"));

        HttpResponse<String> scrape = fetch(managementPort, "/actuator/prometheus", null);
        assertEquals(200, scrape.statusCode());
        String body = scrape.body();
        assertTrue(body.contains("gateway_invocations_total{"), "the invocation counter is exported");
        assertTrue(body.contains("gateway_invocation_duration_seconds_bucket{"), "the timer has buckets");
        assertTrue(body.contains("status=\"OK\""));
        assertTrue(body.contains("task_class=\"SUMMARY\""));
        assertTrue(body.contains("gateway_budget_reconcile_runs_total{"), "reconciler outcomes are pre-registered");
        assertFalse(body.contains(tenant), "the scrape carries no tenant id");
        assertFalse(body.contains("scrape me"), "the scrape carries no request text");

        // the API port: the endpoint is not reachable there, with or without a token
        int anonymous = fetch(port, "/actuator/prometheus", null).statusCode();
        int authorised = fetch(port, "/actuator/prometheus", token).statusCode();
        assertTrue(anonymous == 401 || anonymous == 404, "anonymous on the API port was " + anonymous);
        assertTrue(authorised == 401 || authorised == 403 || authorised == 404,
                "with a token on the API port was " + authorised);

        // nothing else under actuator is exposed on either port
        // (the management port is behind the same security chain: an unexposed endpoint is refused, not served)
        int managementEnv = fetch(managementPort, "/actuator/env", null).statusCode();
        assertTrue(managementEnv == 401 || managementEnv == 404, "env on the management port was " + managementEnv);
        int env = fetch(port, "/actuator/env", null).statusCode();
        assertTrue(env == 401 || env == 404, "env on the API port was " + env);
        // the probes moved with the management port
        assertEquals(200, fetch(managementPort, "/actuator/health/readiness", null).statusCode());
    }
}

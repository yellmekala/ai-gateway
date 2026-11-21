// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.aggregator.consume;

import com.explore.aigateway.aggregator.support.AbstractAggregatorIT;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 10.1, the aggregator's half. Its own meters (events by outcome, consumer lag, environment retries) are served
 * on the management port and not on the API port; the shared context has no management port, so this one starts its
 * own, with metric export switched on (Spring Boot switches it off inside tests).
 */
@AutoConfigureObservability
@TestPropertySource(properties = "management.server.port=0")
@DisplayName("The aggregator serves metrics on the management port only (10.1)")
class AggregatorPrometheusIT extends AbstractAggregatorIT {

    @LocalManagementPort
    int managementPort;

    private static HttpResponse<String> fetch(int port, String path) throws IOException, InterruptedException {
        return HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    @DisplayName("the management port exports the consumer's meters with outcome labels only; the API port refuses")
    void managementPortOnly() throws Exception {
        HttpResponse<String> scrape = fetch(managementPort, "/actuator/prometheus");
        assertEquals(200, scrape.statusCode());
        String body = scrape.body();
        assertTrue(body.contains("aggregator_events_total{"), "events by outcome");
        assertTrue(body.contains("outcome=\"dead_lettered\""));
        assertTrue(body.contains("aggregator_consumer_lag"));
        assertTrue(body.contains("aggregator_environment_retries_total"));
        assertFalse(body.contains("tenant"), "no tenant in a label");

        int api = fetch(port, "/actuator/prometheus").statusCode();
        assertTrue(api == 401 || api == 404, "the API port must not serve metrics, was " + api);
        int env = fetch(managementPort, "/actuator/env").statusCode();
        assertTrue(env == 401 || env == 404, "nothing else is exposed, env was " + env);
    }
}

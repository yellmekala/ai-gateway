// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.comparison;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

/**
 * Plan 11.9 without AWS: the comparison harness end to end against a local Converse fake, in the default build. It
 * proves the run, the ledger read-back and the table, so the live run needs only credentials. The fake gives the same
 * sentence to every question, so its property pass rate is meaningless and the row says "fake".
 */
@ActiveProfiles("bedrock")
@DisplayName("Provider comparison harness, on a Converse fake (plan 11.9)")
class ComparisonHarnessIT extends ProviderComparisonRun {

    private static final HttpServer CONVERSE;

    static {
        System.setProperty("aws.accessKeyId", "AKIAIOSFODNN7EXAMPLE");
        System.setProperty("aws.secretAccessKey", "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY");
        try {
            CONVERSE = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        CONVERSE.createContext("/model/", exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] out = ("{\"output\":{\"message\":{\"role\":\"assistant\",\"content\":[{\"text\":\"a fixed answer\"}]}},"
                    + "\"stopReason\":\"end_turn\",\"usage\":{\"inputTokens\":30,\"outputTokens\":3,\"totalTokens\":33},"
                    + "\"metrics\":{\"latencyMs\":1}}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.getResponseHeaders().add("x-amzn-RequestId", "req-harness");
            exchange.sendResponseHeaders(200, out.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(out);
            }
        });
        CONVERSE.start();
    }

    @DynamicPropertySource
    static void fakeBedrock(DynamicPropertyRegistry registry) {
        registry.add("gateway.bedrock.endpoint", () -> "http://127.0.0.1:" + CONVERSE.getAddress().getPort());
        registry.add("gateway.bedrock.connect-timeout", () -> "200ms");
        registry.add("gateway.bedrock.read-timeout", () -> "2s");
        registry.add("gateway.routing.models", () -> "bedrock-nova-micro");
        registry.add("gateway.egress.allowed-hosts", () -> "localhost,127.0.0.1");
    }

    @AfterAll
    static void stop() {
        CONVERSE.stop(0);
    }

    @Override
    protected boolean fake() {
        return true;
    }
}

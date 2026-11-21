// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.invocation;

import com.explore.aigateway.api.support.AbstractApiIT;
import com.explore.aigateway.api.support.TestTokens;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 11.1, end to end: the whole gateway under the {@code bedrock} profile, routed by the catalogue to
 * {@code bedrock-nova-micro}, through the real AWS SDK client to a local fake of Converse. Proves the ADR-10 criterion
 * at the application level: a new adapter, a catalogue row and a price row, and the ledger, cost engine, budget and
 * failure policy work unchanged.
 * <p>
 * Credentials are the AWS documentation's example pair, set as system properties for the SDK's default chain, as a
 * deployment's task role would supply real ones. No AWS account is used.
 */
@ActiveProfiles("bedrock")
@DisplayName("The gateway routes to Bedrock through the catalogue (plan 11.1)")
class BedrockGatewayIT extends AbstractApiIT {

    private static final HttpServer CONVERSE;
    private static final AtomicInteger REQUESTS = new AtomicInteger();
    private static final AtomicReference<String> NEXT = new AtomicReference<>("ok");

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
            REQUESTS.incrementAndGet();
            boolean ok = "ok".equals(NEXT.get());
            String body = ok
                    ? "{\"output\":{\"message\":{\"role\":\"assistant\",\"content\":[{\"text\":\"reconciled\"}]}},"
                      + "\"stopReason\":\"end_turn\",\"usage\":{\"inputTokens\":2000,\"outputTokens\":500,"
                      + "\"totalTokens\":2500},\"metrics\":{\"latencyMs\":5}}"
                    : "{\"__type\":\"ModelTimeoutException\",\"message\":\"too long\"}";
            byte[] out = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.getResponseHeaders().add("x-amzn-RequestId", "req-gateway-it");
            if (!ok) {
                exchange.getResponseHeaders().add("x-amzn-ErrorType", "ModelTimeoutException:");
            }
            exchange.sendResponseHeaders(ok ? 200 : 408, out.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(out);
            }
        });
        CONVERSE.start();
    }

    @Autowired
    private JdbcTemplate jdbc;

    @DynamicPropertySource
    static void bedrock(DynamicPropertyRegistry registry) {
        registry.add("gateway.bedrock.endpoint", () -> "http://127.0.0.1:" + CONVERSE.getAddress().getPort());
        registry.add("gateway.bedrock.connect-timeout", () -> "200ms");
        registry.add("gateway.bedrock.read-timeout", () -> "2s");
        registry.add("gateway.routing.models", () -> "bedrock-nova-micro");
        registry.add("gateway.egress.allowed-hosts", () -> "localhost,127.0.0.1");
        registry.add("gateway.provider.max-attempts", () -> "3");
        registry.add("gateway.provider.retry-backoff", () -> "10ms");
    }

    @AfterAll
    static void stop() {
        CONVERSE.stop(0);
    }

    @BeforeEach
    void reset() {
        REQUESTS.set(0);
        NEXT.set("ok");
    }

    @Test
    @DisplayName("a governed call: OK, provider BEDROCK, priced from the Bedrock price row, one request")
    void governedCall() {
        String tenant = "tenant-bedrock-" + UUID.randomUUID();
        Reply reply = chat(TestTokens.consumer(tenant), "k-" + UUID.randomUUID(), chatBody("reconcile account 7"));

        assertEquals(200, reply.status(), reply.body().toString());
        assertEquals(1, REQUESTS.get());
        Map<String, Object> row = jdbc.queryForMap("""
                SELECT status, model_key, provider, pricing_version, region, input_tokens, output_tokens,
                       actual_cost_usd
                  FROM invocation_ledger WHERE tenant_id = ?
                """, tenant);
        assertEquals("OK", row.get("status"));
        assertEquals("bedrock-nova-micro", row.get("model_key"));
        assertEquals("BEDROCK", row.get("provider"));
        assertEquals("bedrock-list-2024-12", row.get("pricing_version"));
        assertEquals("us-east-1", row.get("region"));
        assertEquals(2000, ((Number) row.get("input_tokens")).intValue());
        // 2000 * 0.000035 / 1000 + 500 * 0.00014 / 1000 = 0.00007 + 0.00007
        assertEquals(0, new BigDecimal("0.00014000").compareTo((BigDecimal) row.get("actual_cost_usd")),
                "cost from the catalogue's Bedrock price, by the unchanged cost engine: " + row.get("actual_cost_usd"));
    }

    @Test
    @DisplayName("Bedrock's 408 is held as unknown with three attempts allowed: one request, never re-sent")
    void modelTimeoutIsNotRetried() {
        NEXT.set("timeout");
        String tenant = "tenant-bedrock-" + UUID.randomUUID();
        Reply reply = chat(TestTokens.consumer(tenant), "k-" + UUID.randomUUID(), chatBody("reconcile account 8"));

        assertEquals("UNKNOWN_OUTCOME", reply.text("code"));
        assertEquals(1, REQUESTS.get(), "three attempts allowed, one request sent");
        String status = jdbc.queryForObject("SELECT status FROM invocation_ledger WHERE tenant_id = ?", String.class,
                tenant);
        assertTrue("UNKNOWN_OUTCOME".equals(status), status);
    }
}

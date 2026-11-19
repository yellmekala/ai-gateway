// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.security;

import com.explore.aigateway.api.support.AbstractApiIT;
import com.explore.aigateway.api.support.TestTokens;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Plan 5.6, the inbound half: request-size limits. The limit is 262,144 bytes (the default). Each
 * message is capped at 32,000 characters and 50 messages, so a request can legally reach 1.6 million
 * characters; the byte limit is what actually bounds the work.
 */
@DisplayName("Request size limit (plan 5.6)")
class RequestSizeLimitIT extends AbstractApiIT {

    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @Autowired
    JdbcTemplate jdbc;

    private static String bodyOfAbout(int bytes) {
        List<Map<String, String>> messages = new ArrayList<>();
        String chunk = "a".repeat(30_000);
        for (int total = 0; total < bytes; total += 30_000) {
            messages.add(Map.of("role", "USER", "content", chunk));
        }
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper()
                    .writeValueAsString(Map.of("taskClass", "SUMMARY", "messages", messages));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private HttpResponse<String> chunked(String token, String key, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/chat"))
                .header("Content-Type", "application/json").header("Idempotency-Key", key)
                .POST(HttpRequest.BodyPublishers.ofInputStream(
                        () -> new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8))))
                .timeout(Duration.ofSeconds(30));
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    @DisplayName("a declared length over the limit is refused with 413 and nothing is written")
    void declaredLengthTooLarge() {
        String key = "key-" + UUID.randomUUID();
        Reply reply = chat(TestTokens.consumer("tenant-size"), key, bodyOfAbout(300_000));

        assertEquals(413, reply.status());
        assertEquals("REQUEST_TOO_LARGE", reply.text("code"));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM invocation_ledger WHERE idempotency_key = ?",
                Integer.class, key));
    }

    @Test
    @DisplayName("a chunked body with no declared length is bounded too")
    void chunkedTooLarge() throws Exception {
        HttpResponse<String> response = chunked(TestTokens.consumer("tenant-size"), "key-" + UUID.randomUUID(),
                bodyOfAbout(300_000));
        assertEquals(413, response.statusCode());
    }

    @Test
    @DisplayName("a chunked body under the limit is replayed to the controller and served")
    void chunkedUnderTheLimitIsServed() throws Exception {
        HttpResponse<String> response = chunked(TestTokens.consumer("tenant-size"), "key-" + UUID.randomUUID(),
                "{\"taskClass\":\"SUMMARY\",\"messages\":[{\"role\":\"USER\",\"content\":\"small chunked call\"}]}");
        assertEquals(200, response.statusCode());
        JsonNode json = objectMapper.readTree(response.body());
        assertEquals("OK", json.get("status").asText());
    }

    @Test
    @DisplayName("a body just under the limit is served, so the limit is not accidentally lower than stated")
    void justUnderTheLimit() {
        Reply reply = chat(TestTokens.consumer("tenant-size"), "key-" + UUID.randomUUID(), bodyOfAbout(200_000));
        assertEquals(200, reply.status());
    }

    @Test
    @DisplayName("the size check comes before authentication: an oversized anonymous body is cut off, not parsed")
    void checkedBeforeAuthentication() {
        Reply reply = chat(null, "key-" + UUID.randomUUID(), bodyOfAbout(300_000));
        assertEquals(413, reply.status());
    }
}

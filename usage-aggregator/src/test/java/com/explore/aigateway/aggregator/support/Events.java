// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.aggregator.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;

/** Builds events from the shared contract fixture, the same file the gateway's producer test asserts against. */
public final class Events {

    public static final Path FIXTURE = Path.of("..", "docs", "contracts", "gateway.calls.v1", "call-recorded.json");
    private static final ObjectMapper JSON = new ObjectMapper();

    private Events() {
    }

    public static String fixtureText() {
        try {
            return Files.readString(FIXTURE, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read " + FIXTURE.toAbsolutePath(), e);
        }
    }

    public static ObjectNode fixture() {
        try {
            return (ObjectNode) JSON.readTree(fixtureText());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    public static byte[] bytes(ObjectNode node) {
        try {
            return JSON.writeValueAsBytes(node);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    public static ObjectNode call(String tenant, UUID id, Instant occurredAt, String status, String cost) {
        ObjectNode node = fixture();
        node.put("eventId", id.toString());
        node.put("tenantId", tenant);
        node.put("occurredAt", occurredAt.toString());
        node.put("producedAt", occurredAt.plusSeconds(1).toString());
        ObjectNode payload = (ObjectNode) node.get("payload");
        payload.put("status", status);
        payload.put("actualCostUsd", cost);
        payload.put("ledgerId", UUID.randomUUID().toString());
        return node;
    }
}

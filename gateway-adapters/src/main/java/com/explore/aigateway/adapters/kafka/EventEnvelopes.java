// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.kafka;

import com.explore.aigateway.core.outbox.OutboxEvent;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

/**
 * The envelope every event travels in (EVENTS.md section 3), serialised once, here.
 * <p>
 * The contract fixture in {@code docs/contracts/} is checked against this class by {@code EventEnvelopeContractTest}
 * and read by the aggregator's parser tests, so the producer and the consumer agree on one file rather than on two
 * pieces of code that happen to match.
 */
public final class EventEnvelopes {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, false);

    private EventEnvelopes() {
    }

    public static ObjectNode envelope(OutboxEvent event, Instant producedAt) {
        ObjectNode root = MAPPER.createObjectNode();
        root.put("eventId", event.id().toString());
        root.put("eventType", event.eventType());
        root.put("schemaVersion", event.schemaVersion());
        root.put("tenantId", event.tenantId());
        root.put("occurredAt", event.createdAt().toString());
        root.put("producedAt", producedAt.toString());
        if (event.correlationId() != null) {
            root.put("correlationId", event.correlationId().toString());
        }
        root.set("payload", MAPPER.valueToTree(event.payload()));
        return root;
    }

    public static byte[] bytes(OutboxEvent event, Instant producedAt) {
        try {
            return MAPPER.writeValueAsString(envelope(event, producedAt)).getBytes(StandardCharsets.UTF_8);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Envelope not serialisable", e);
        }
    }
}

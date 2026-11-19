// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.aggregator.event;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Reads one record from {@code gateway.calls.v1} (EVENTS.md sections 3, 4 and 7).
 * <p>
 * <b>Strict about what it relies on, silent about the rest.</b> A field the rollup uses must be present and the
 * right shape, or the record is poison. A field it does not know is ignored. An unknown {@code status} is kept as
 * written. An unknown {@code eventType} is not an error: it is not a call, so the caller skips it.
 * <p>
 * <b>The key must agree with the envelope.</b> The record key is the tenant the producer partitioned by. If the
 * envelope names another tenant the record is refused: it is cheap to check, and the alternative is to credit one
 * tenant's usage to another.
 */
public final class EventParser {

    public static final int SUPPORTED_SCHEMA_VERSION = 1;
    public static final String CALL_RECORDED = "gateway.call.recorded";
    public static final int MAX_RECORD_BYTES = 64 * 1024;

    private static final Pattern DECIMAL = Pattern.compile("-?[0-9]{1,18}(\\.[0-9]{1,8})?");
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:/@-]{0,127}");
    private static final Pattern ENUM_NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_]{0,63}");

    private final ObjectMapper json = new ObjectMapper();

    /**
     * @return the event, or empty when the record is well formed but not a call (nothing for a rollup to do)
     * @throws PoisonEventException when the record can never be processed
     */
    public Optional<ParsedEvent> parse(String key, byte[] value) {
        if (value == null || value.length == 0) {
            throw new PoisonEventException("EMPTY_RECORD");
        }
        if (value.length > MAX_RECORD_BYTES) {
            throw new PoisonEventException("PAYLOAD_TOO_LARGE");
        }
        JsonNode root;
        try {
            root = json.readTree(value);
        } catch (java.io.IOException e) {
            throw new PoisonEventException("NOT_JSON");
        }
        if (root == null || !root.isObject()) {
            throw new PoisonEventException("NOT_AN_OBJECT");
        }

        UUID eventId = uuid(root, "eventId");
        String eventType = text(root, "eventType", IDENTIFIER);
        int version = integer(root, "schemaVersion");
        if (version < 1 || version > SUPPORTED_SCHEMA_VERSION) {
            throw new PoisonEventException("SCHEMA_INCOMPATIBLE");
        }
        String tenantId = text(root, "tenantId", IDENTIFIER);
        if (key == null || !key.equals(tenantId)) {
            throw new PoisonEventException("TENANT_KEY_MISMATCH");
        }
        Instant occurredAt = instant(root, "occurredAt");
        Instant producedAt = instant(root, "producedAt");

        if (!CALL_RECORDED.equals(eventType)) {
            return Optional.empty();
        }
        JsonNode payload = root.get("payload");
        if (payload == null || !payload.isObject()) {
            throw new PoisonEventException("MISSING_FIELD:payload");
        }
        String status = text(payload, "status", ENUM_NAME);
        String modelKey = payload.has("modelKey") ? text(payload, "modelKey", IDENTIFIER) : "";
        long input = payload.has("inputTokens") ? count(payload, "inputTokens") : 0;
        long output = payload.has("outputTokens") ? count(payload, "outputTokens") : 0;
        BigDecimal cost = payload.has("actualCostUsd") ? decimal(payload, "actualCostUsd") : BigDecimal.ZERO;
        // Same rule as the gateway's SQL rollup: an estimate counts as one only if there is a figure to be wrong about.
        boolean estimated = payload.has("usageSource")
                && "ESTIMATED".equals(text(payload, "usageSource", ENUM_NAME))
                && (payload.has("inputTokens") || payload.has("outputTokens"));

        return Optional.of(new ParsedEvent(eventId, eventType, version, tenantId, occurredAt, producedAt,
                new ParsedEvent.Call(status, modelKey, input, output, cost, estimated)));
    }

    private static JsonNode field(JsonNode node, String name) {
        JsonNode value = node.get(name);
        if (value == null || value.isNull()) {
            throw new PoisonEventException("MISSING_FIELD:" + name);
        }
        return value;
    }

    private static String text(JsonNode node, String name, Pattern shape) {
        JsonNode value = field(node, name);
        if (!value.isTextual() || !shape.matcher(value.asText()).matches()) {
            throw new PoisonEventException("INVALID_FIELD:" + name);
        }
        return value.asText();
    }

    private static UUID uuid(JsonNode node, String name) {
        JsonNode value = field(node, name);
        try {
            if (!value.isTextual()) {
                throw new IllegalArgumentException();
            }
            return UUID.fromString(value.asText());
        } catch (IllegalArgumentException e) {
            throw new PoisonEventException("INVALID_FIELD:" + name);
        }
    }

    private static int integer(JsonNode node, String name) {
        JsonNode value = field(node, name);
        if (!value.isInt()) {
            throw new PoisonEventException("INVALID_FIELD:" + name);
        }
        return value.asInt();
    }

    private static long count(JsonNode node, String name) {
        JsonNode value = field(node, name);
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.asLong() < 0) {
            throw new PoisonEventException("INVALID_FIELD:" + name);
        }
        return value.asLong();
    }

    /** Money is a decimal string, never a JSON number: a number would have been parsed as a double on the way. */
    private static BigDecimal decimal(JsonNode node, String name) {
        JsonNode value = field(node, name);
        if (!value.isTextual() || !DECIMAL.matcher(value.asText()).matches()) {
            throw new PoisonEventException("INVALID_FIELD:" + name);
        }
        return new BigDecimal(value.asText());
    }

    private static Instant instant(JsonNode node, String name) {
        JsonNode value = field(node, name);
        try {
            if (!value.isTextual()) {
                throw new DateTimeParseException("not text", "", 0);
            }
            return Instant.parse(value.asText());
        } catch (DateTimeParseException e) {
            throw new PoisonEventException("INVALID_FIELD:" + name);
        }
    }
}

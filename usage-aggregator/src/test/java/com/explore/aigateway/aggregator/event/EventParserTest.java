// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.aggregator.event;

import com.explore.aigateway.aggregator.support.Events;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The consumer side of the contract. The fixture is the file the gateway's producer test asserts against, so a
 * change on either side that the other cannot read fails a build.
 */
class EventParserTest {

    private final EventParser parser = new EventParser();

    private PoisonEventException poison(String key, byte[] value) {
        return org.junit.jupiter.api.Assertions.assertThrows(PoisonEventException.class, () -> parser.parse(key, value));
    }

    @Test
    void theSharedFixtureParses() {
        ParsedEvent event = parser.parse("tenant-contract", Events.fixtureText().getBytes(StandardCharsets.UTF_8))
                .orElseThrow();
        assertThat(event.eventId().toString()).isEqualTo("5f6c0c1e-6c8a-4a3c-9b3e-2d4f1a7b8c90");
        assertThat(event.tenantId()).isEqualTo("tenant-contract");
        assertThat(event.occurredAt()).isEqualTo(Instant.parse("2026-11-10T09:15:30.123Z"));
        assertThat(event.call().status()).isEqualTo("OK");
        assertThat(event.call().modelKey()).isEqualTo("openai-gpt-4o-mini");
        assertThat(event.call().inputTokens()).isEqualTo(30);
        assertThat(event.call().outputTokens()).isEqualTo(62);
        assertThat(event.call().actualCostUsd()).isEqualByComparingTo(new BigDecimal("0.00004170"));
        assertThat(event.call().estimated()).isFalse();
    }

    @Test
    void anUnknownFieldIsIgnoredWithinAVersion() {
        ObjectNode node = Events.fixture();
        node.put("addedLater", "x");
        ((ObjectNode) node.get("payload")).put("alsoNew", 7);
        assertThat(parser.parse("tenant-contract", Events.bytes(node))).isPresent();
    }

    @Test
    void anUnknownStatusIsKeptRawNotClassified() {
        ObjectNode node = Events.fixture();
        ((ObjectNode) node.get("payload")).put("status", "SOMETHING_NEW");
        assertThat(parser.parse("tenant-contract", Events.bytes(node)).orElseThrow().call().status())
                .isEqualTo("SOMETHING_NEW");
    }

    @Test
    void anUnknownEventTypeIsIgnoredNotPoison() {
        ObjectNode node = Events.fixture();
        node.put("eventType", "gateway.something.else");
        assertThat(parser.parse("tenant-contract", Events.bytes(node))).isEmpty();
    }

    @Test
    void aNewerSchemaVersionIsPoison() {
        ObjectNode node = Events.fixture();
        node.put("schemaVersion", 2);
        assertThat(poison("tenant-contract", Events.bytes(node)).code()).isEqualTo("SCHEMA_INCOMPATIBLE");
    }

    @Test
    void aMissingRequiredFieldNamesTheFieldNotTheValue() {
        ObjectNode node = Events.fixture();
        node.remove("occurredAt");
        assertThat(poison("tenant-contract", Events.bytes(node)).code()).isEqualTo("MISSING_FIELD:occurredAt");
    }

    @Test
    void garbageIsPoison() {
        assertThat(poison("k", "not json at all".getBytes(StandardCharsets.UTF_8)).code()).isEqualTo("NOT_JSON");
        assertThat(poison("k", "[1,2]".getBytes(StandardCharsets.UTF_8)).code()).isEqualTo("NOT_AN_OBJECT");
        assertThat(poison("k", new byte[0]).code()).isEqualTo("EMPTY_RECORD");
        assertThat(poison("k", new byte[EventParser.MAX_RECORD_BYTES + 1]).code()).isEqualTo("PAYLOAD_TOO_LARGE");
    }

    @Test
    void aMoneyFigureThatIsAJsonNumberIsPoison() {
        // Money travels as a decimal string. A JSON number would pass through a double somewhere.
        ObjectNode node = Events.fixture();
        ((ObjectNode) node.get("payload")).put("actualCostUsd", 0.0000417);
        assertThat(poison("tenant-contract", Events.bytes(node)).code()).startsWith("INVALID_FIELD");
    }

    @Test
    void aKeyThatDisagreesWithTheEnvelopeTenantIsPoison() {
        assertThat(poison("another-tenant", Events.fixtureText().getBytes(StandardCharsets.UTF_8)).code())
                .isEqualTo("TENANT_KEY_MISMATCH");
        assertThat(poison(null, Events.fixtureText().getBytes(StandardCharsets.UTF_8)).code())
                .isEqualTo("TENANT_KEY_MISMATCH");
    }

    @Test
    void aPoisonCodeNeverCarriesTheOffendingValue() {
        ObjectNode node = Events.fixture();
        node.put("tenantId", "bad tenant with spaces and a secret-looking sk-123");
        PoisonEventException e = poison("x", Events.bytes(node));
        assertThat(e.code()).doesNotContain("secret").doesNotContain("sk-123");
        assertThatThrownBy(() -> parser.parse("x", Events.bytes(node))).hasMessageNotContaining("secret");
    }
}

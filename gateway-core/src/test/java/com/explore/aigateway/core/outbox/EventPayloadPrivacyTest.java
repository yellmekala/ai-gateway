// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.outbox;

import com.explore.aigateway.core.invocation.ExecutionCertainty;
import com.explore.aigateway.core.invocation.InvocationStatus;
import com.explore.aigateway.core.invocation.TaskClass;
import com.explore.aigateway.core.invocation.UsageSource;
import com.explore.aigateway.core.ledger.LedgerEntry;
import com.explore.aigateway.core.ledger.RetentionClass;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>Release-blocking</b> (plan 8.3, ADR-8). No field of a published event can carry free text.
 * <p>
 * Three layers, each tested here: every allow-listed key has a declared kind, and no kind admits prose; a real
 * event built from the ledger passes; and a value that could be text, put where an identifier belongs, is refused
 * before publication. A new payload key without a kind, or a kind loose enough to hold a sentence, fails this
 * test and the build.
 */
@DisplayName("Event payload privacy (blocking)")
class EventPayloadPrivacyTest {

    private static final String PROSE = "Customer John Smith asked about account 4111 1111 1111 1111";

    private static LedgerEntry entry(String modelKey, String promptId) {
        return new LedgerEntry(UUID.randomUUID(), "tenant-a", "subject-1", UUID.randomUUID(), "key-1",
                TaskClass.SUMMARY, InvocationStatus.OK, modelKey, "OPENAI", "routing reason is free text", false,
                promptId, 3, "a".repeat(64), "p1", 120, 40, 0, UsageSource.PROVIDER_REPORTED,
                new BigDecimal("0.00030000"), new BigDecimal("0.00025500"), "openai-2026-09", "us", 12, 900, "L2",
                ExecutionCertainty.EXECUTED, null, RetentionClass.STANDARD, Instant.parse("2026-11-09T10:00:00Z"));
    }

    @Test
    @DisplayName("every key either builder may emit has a declared kind")
    void everyAllowListedKeyHasAKind() {
        Set<String> allowed = new HashSet<>(OutboxEvents.CALL_KEYS);
        allowed.addAll(OutboxEvents.PROMPT_KEYS);
        Set<String> undeclared = new HashSet<>(allowed);
        undeclared.removeAll(EventPayloadPolicy.FIELDS.keySet());
        assertTrue(undeclared.isEmpty(), "allow-listed keys with no declared kind: " + undeclared);
    }

    @Test
    @DisplayName("no kind exists that could hold text")
    void noKindForText() {
        for (EventFieldKind kind : EventFieldKind.values()) {
            assertFalse(kind.accepts(PROSE), kind + " accepts a sentence");
            assertFalse(kind.accepts("two words"), kind + " accepts whitespace");
            assertFalse(kind.accepts("x".repeat(129)), kind + " accepts an unbounded string");
        }
        assertEquals(Set.of("UUID_STRING", "ENUM_NAME", "IDENTIFIER", "SHA256_HEX", "DECIMAL_STRING", "INTEGER",
                        "BOOLEAN"),
                new HashSet<>(Arrays.stream(EventFieldKind.values()).map(Enum::name).toList()),
                "adding a kind is a privacy decision: review it, then update this list");
    }

    @Test
    @DisplayName("a real call-recorded event from the ledger passes, with every key it carries")
    void realCallEventPasses() {
        OutboxEvent event = OutboxEvents.callRecorded(entry("openai-gpt-4o-mini", "recon.break-class"));
        assertEquals(List.of(), EventPayloadPolicy.violations(event));
        assertTrue(event.payload().size() >= 20, "the test should exercise nearly every key");
    }

    @ParameterizedTest(name = "prose in {0} is refused")
    @ValueSource(strings = {"modelKey", "promptId"})
    @DisplayName("text where an identifier belongs is refused before publication")
    void proseInAnIdentifierIsRefused(String field) {
        LedgerEntry leaky = field.equals("modelKey") ? entry(PROSE, "p") : entry("m", PROSE);
        OutboxEvent event = OutboxEvents.callRecorded(leaky);

        List<String> problems = EventPayloadPolicy.violations(event);
        assertEquals(1, problems.size(), problems.toString());
        assertTrue(problems.get(0).startsWith(field + ":"), problems.get(0));
        assertFalse(problems.get(0).contains("John"), "the reason names the key, never the value");
    }

    @Test
    @DisplayName("a key nobody declared is refused even if it slipped past a builder")
    void undeclaredKeyRefused() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ledgerId", UUID.randomUUID().toString());
        payload.put("responsePreview", "short");
        OutboxEvent event = new OutboxEvent(UUID.randomUUID(), "tenant-a", "invocation", UUID.randomUUID(),
                OutboxEvents.CALLS_TOPIC, OutboxEvents.CALL_RECORDED, 1, null, payload, Instant.now());
        assertEquals(List.of("responsePreview: no declared kind"), EventPayloadPolicy.violations(event));
    }

    @Test
    @DisplayName("money is a decimal string, never a JSON number")
    void moneyIsADecimalString() {
        assertTrue(EventFieldKind.DECIMAL_STRING.accepts("0.00025500"));
        assertFalse(EventFieldKind.DECIMAL_STRING.accepts(0.000255d));
        assertFalse(EventFieldKind.DECIMAL_STRING.accepts("1e-4"));
    }
}

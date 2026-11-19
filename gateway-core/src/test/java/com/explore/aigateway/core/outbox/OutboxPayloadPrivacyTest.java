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

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The outbox payload is a projection of the ledger with the free-text fields left out. The full
 * release-blocking EventPayloadPrivacyTest arrives with the broker in Phase 8; this is the part that
 * can be checked now, at the builder.
 */
@DisplayName("Outbox payload privacy")
class OutboxPayloadPrivacyTest {

    @Test
    @DisplayName("call-recorded carries identifiers and numbers, not routing text or the subject")
    void callRecordedIsMinimal() {
        LedgerEntry entry = new LedgerEntry(UUID.randomUUID(), "tenant-a", "subject-who-must-not-leak",
                UUID.randomUUID(), "idem-key-must-not-leak", TaskClass.SUMMARY, InvocationStatus.OK,
                "stub-echo", "STUB", "routing reason is free text", false, "recon.summary", 3,
                "a".repeat(64), "p1", 10, 4, 0, UsageSource.PROVIDER_REPORTED, null,
                new BigDecimal("0.00421500"), null, null, 12, 7, null, ExecutionCertainty.EXECUTED, null,
                RetentionClass.STANDARD, Instant.parse("2026-11-09T10:00:00Z"));

        OutboxEvent event = OutboxEvents.callRecorded(entry);

        assertEquals(entry.id(), event.aggregateId());
        assertEquals(entry.correlationId(), event.correlationId());
        assertEquals(entry.createdAt(), event.createdAt(), "occurredAt is the ledger time, not publish time");
        assertTrue(OutboxEvents.CALL_KEYS.containsAll(event.payload().keySet()));
        assertEquals("0.00421500", event.payload().get("actualCostUsd"), "money travels as a decimal string");

        String all = event.payload().values().toString();
        assertFalse(all.contains("must-not-leak"));
        assertFalse(all.contains("free text"));
    }

    @Test
    void keysOffTheAllowListAreRefused() {
        assertThrows(IllegalStateException.class,
                () -> OutboxEvents.check(Map.of("promptText", "x"), OutboxEvents.CALL_KEYS));
    }
}

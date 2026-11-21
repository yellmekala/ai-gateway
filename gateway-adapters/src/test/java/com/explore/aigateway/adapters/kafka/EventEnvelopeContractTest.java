// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.kafka;

import com.explore.aigateway.core.invocation.ExecutionCertainty;
import com.explore.aigateway.core.invocation.InvocationStatus;
import com.explore.aigateway.core.invocation.TaskClass;
import com.explore.aigateway.core.invocation.UsageSource;
import com.explore.aigateway.core.ledger.LedgerEntry;
import com.explore.aigateway.core.ledger.RetentionClass;
import com.explore.aigateway.core.outbox.EventPayloadPolicy;
import com.explore.aigateway.core.outbox.OutboxEvent;
import com.explore.aigateway.core.outbox.OutboxEvents;
import com.explore.aigateway.core.sensitivity.DataSensitivity;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The producer half of the event contract (plan 8.3, 8.5). The envelope this module publishes for a known ledger
 * row must equal {@code docs/contracts/gateway.calls.v1/call-recorded.json}. The aggregator's parser tests read the
 * same file, so a change on either side that breaks the other fails a build, without either module depending on
 * the other's code.
 */
@DisplayName("Event envelope contract (producer side)")
class EventEnvelopeContractTest {

    static final Path FIXTURE = Path.of("..", "docs", "contracts", "gateway.calls.v1", "call-recorded.json");

    @Test
    @DisplayName("the envelope for the contract's ledger row is exactly the published fixture")
    void envelopeMatchesTheFixture() throws Exception {
        LedgerEntry entry = new LedgerEntry(UUID.fromString("11111111-2222-4333-8444-555555555555"),
                "tenant-contract", "subject-1", UUID.fromString("0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d"), "key-1",
                TaskClass.SUMMARY, InvocationStatus.OK, "openai-gpt-4o-mini", "OPENAI", "first configured model",
                false, "recon.break-class", 2,
                "9f2c0000000000000000000000000000000000000000000000000000000000aa", "p1", 30, 62, 0,
                UsageSource.PROVIDER_REPORTED, new BigDecimal("0.00005000"), new BigDecimal("0.00004170"),
                "openai-2026-09", "us", 41, 7245, "L2", ExecutionCertainty.EXECUTED, null, RetentionClass.STANDARD,
                Instant.parse("2026-11-10T09:15:30.123Z"), null, DataSensitivity.INTERNAL);
        OutboxEvent built = OutboxEvents.callRecorded(entry);
        OutboxEvent event = new OutboxEvent(UUID.fromString("5f6c0c1e-6c8a-4a3c-9b3e-2d4f1a7b8c90"), built.tenantId(),
                built.aggregateType(), built.aggregateId(), built.topic(), built.eventType(), built.schemaVersion(),
                built.correlationId(), built.payload(), built.createdAt());

        assertEquals(List.of(), EventPayloadPolicy.violations(event), "the fixture itself must pass the policy");
        ObjectMapper json = new ObjectMapper();
        JsonNode expected = json.readTree(Files.readString(FIXTURE));
        JsonNode actual = json.readTree(EventEnvelopes.bytes(event, Instant.parse("2026-11-10T09:15:31.004Z")));
        assertEquals(expected, actual);
    }
}

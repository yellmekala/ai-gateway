// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.ledger;

import com.explore.aigateway.api.support.AbstractApiIT;
import com.explore.aigateway.core.invocation.ExecutionCertainty;
import com.explore.aigateway.core.invocation.InvocationStatus;
import com.explore.aigateway.core.invocation.TaskClass;
import com.explore.aigateway.core.invocation.UsageSource;
import com.explore.aigateway.core.ledger.LedgerEntry;
import com.explore.aigateway.core.ledger.LedgerStore;
import com.explore.aigateway.core.ledger.RetentionClass;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("Ledger persistence (plan 1.2)")
class LedgerPersistenceIT extends AbstractApiIT {

    @Autowired
    LedgerStore ledgerStore;

    @Test
    @DisplayName("a row round-trips exactly, including NUMERIC(18,8) money, and only for its tenant")
    void roundTrip() {
        UUID id = UUID.randomUUID();
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        BigDecimal cost = new BigDecimal("0.00012345");
        LedgerEntry entry = new LedgerEntry(id, "tenant-ledger", "user-1", UUID.randomUUID(), "k-1",
                TaskClass.EXTRACTION, InvocationStatus.OK, "stub-echo", "STUB", "test", false,
                "prompt-1", 3, "a".repeat(64), "p1", 10, 5, 0, UsageSource.PROVIDER_REPORTED,
                cost, cost, "pv-1", "eu-west-1", 12, 7, "NONE", ExecutionCertainty.EXECUTED, null,
                RetentionClass.STANDARD, now);

        ledgerStore.append(entry);

        LedgerEntry read = ledgerStore.findById("tenant-ledger", id).orElseThrow();
        assertEquals(entry, read);
        assertEquals(0, cost.compareTo(read.actualCostUsd()));
        assertTrue(ledgerStore.findById("someone-else", id).isEmpty());
        assertEquals(id, ledgerStore.findByCorrelationId("tenant-ledger", entry.correlationId()).orElseThrow().id());
    }
}

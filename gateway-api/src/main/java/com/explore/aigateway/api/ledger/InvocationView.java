// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.ledger;

import com.explore.aigateway.core.invocation.ExecutionCertainty;
import com.explore.aigateway.core.invocation.InvocationStatus;
import com.explore.aigateway.core.invocation.TaskClass;
import com.explore.aigateway.core.invocation.UsageSource;
import com.explore.aigateway.core.ledger.LedgerEntry;
import com.explore.aigateway.core.sensitivity.DataSensitivity;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** What an API caller may see of a ledger row. No tenant id: the caller already knows its own. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record InvocationView(UUID invocationId,
                             UUID correlationId,
                             TaskClass taskClass,
                             InvocationStatus status,
                             String modelKey,
                             String provider,
                             Integer inputTokens,
                             Integer outputTokens,
                             UsageSource usageSource,
                             BigDecimal actualCostUsd,
                             ExecutionCertainty executionCertainty,
                             int gatewayLatencyMs,
                             Instant createdAt,
                             Integer firstTokenMs,
                             DataSensitivity dataSensitivity) {

    public static InvocationView from(LedgerEntry e) {
        return new InvocationView(e.id(), e.correlationId(), e.taskClass(), e.status(), e.modelKey(), e.provider(),
                e.inputTokens(), e.outputTokens(), e.usageSource(), e.actualCostUsd(), e.executionCertainty(),
                e.gatewayLatencyMs(), e.createdAt(), e.firstTokenMs(), e.dataSensitivity());
    }
}

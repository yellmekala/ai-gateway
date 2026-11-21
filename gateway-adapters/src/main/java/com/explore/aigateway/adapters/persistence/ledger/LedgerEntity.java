// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.persistence.ledger;

import com.explore.aigateway.core.invocation.ExecutionCertainty;
import com.explore.aigateway.core.invocation.FinishReason;
import com.explore.aigateway.core.ledger.ToolActivity;
import com.explore.aigateway.core.invocation.InvocationStatus;
import com.explore.aigateway.core.invocation.TaskClass;
import com.explore.aigateway.core.invocation.UsageSource;
import com.explore.aigateway.core.sensitivity.DataSensitivity;
import com.explore.aigateway.core.ledger.LedgerEntry;
import com.explore.aigateway.core.ledger.RetentionClass;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import org.springframework.data.domain.Persistable;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * JPA mapping for a ledger row.
 * <p>
 * Implements {@link Persistable} with {@code isNew() == true} so that {@code save} always means
 * {@code persist}. Without it, Spring Data would call {@code merge} for an entity with an assigned
 * id, which first SELECTs and could issue an UPDATE: the one statement this table must never see.
 * There are no setters; a row is built once from a {@link LedgerEntry} and never changed.
 */
@Entity
@Table(name = "invocation_ledger")
@IdClass(LedgerEntityId.class)
public class LedgerEntity implements Persistable<LedgerEntityId> {

    @Id
    private UUID id;
    @Id
    @Column(name = "created_at")
    private Instant createdAt;

    private String tenantId;
    private String subject;
    private UUID correlationId;
    private String idempotencyKey;
    @Enumerated(EnumType.STRING)
    private TaskClass taskClass;
    @Enumerated(EnumType.STRING)
    private InvocationStatus status;
    private String modelKey;
    private String provider;
    private String routingReason;
    @Column(name = "is_fallback")
    private boolean fallback;
    private String promptId;
    private Integer promptVersion;
    private String resolvedPromptHash;
    private String policyVersion;
    private Integer inputTokens;
    private Integer outputTokens;
    private Integer cachedInputTokens;
    @Enumerated(EnumType.STRING)
    private UsageSource usageSource;
    private BigDecimal estimatedCostUsd;
    private BigDecimal actualCostUsd;
    private String pricingVersion;
    private String region;
    private int gatewayLatencyMs;
    private Integer providerLatencyMs;
    private Integer firstTokenMs;
    @Enumerated(EnumType.STRING)
    private DataSensitivity dataSensitivity;
    private String cacheTier;
    @Enumerated(EnumType.STRING)
    private ExecutionCertainty executionCertainty;
    private UUID reservationId;
    @Enumerated(EnumType.STRING)
    private RetentionClass retentionClass;
    // D1.3.1: run id, tool names and counts. Never arguments or results.
    private String agentRunId;
    private String toolsOffered;
    private Short toolsOfferedCount;
    private String toolsCalled;
    private Short toolCallsCount;
    @Enumerated(EnumType.STRING)
    private FinishReason finishReason;

    protected LedgerEntity() {
    }

    static LedgerEntity from(LedgerEntry e) {
        LedgerEntity row = new LedgerEntity();
        row.id = e.id();
        row.createdAt = e.createdAt();
        row.tenantId = e.tenantId();
        row.subject = e.subject();
        row.correlationId = e.correlationId();
        row.idempotencyKey = e.idempotencyKey();
        row.taskClass = e.taskClass();
        row.status = e.status();
        row.modelKey = e.modelKey();
        row.provider = e.provider();
        row.routingReason = e.routingReason();
        row.fallback = e.fallback();
        row.promptId = e.promptId();
        row.promptVersion = e.promptVersion();
        row.resolvedPromptHash = e.resolvedPromptHash();
        row.policyVersion = e.policyVersion();
        row.inputTokens = e.inputTokens();
        row.outputTokens = e.outputTokens();
        row.cachedInputTokens = e.cachedInputTokens();
        row.usageSource = e.usageSource();
        row.estimatedCostUsd = e.estimatedCostUsd();
        row.actualCostUsd = e.actualCostUsd();
        row.pricingVersion = e.pricingVersion();
        row.region = e.region();
        row.gatewayLatencyMs = e.gatewayLatencyMs();
        row.providerLatencyMs = e.providerLatencyMs();
        row.firstTokenMs = e.firstTokenMs();
        row.dataSensitivity = e.dataSensitivity();
        row.cacheTier = e.cacheTier();
        row.executionCertainty = e.executionCertainty();
        row.reservationId = e.reservationId();
        row.retentionClass = e.retentionClass();
        ToolActivity tools = e.toolActivity();
        if (tools != null) {
            row.agentRunId = tools.agentRunId();
            row.toolsOffered = ToolActivity.joined(tools.offered());
            row.toolsOfferedCount = tools.offered().isEmpty() ? null : (short) tools.offered().size();
            row.toolsCalled = ToolActivity.joined(tools.called());
            row.toolCallsCount = tools.offered().isEmpty() && tools.callCount() == 0 ? null : (short) tools.callCount();
        }
        row.finishReason = e.finishReason();
        return row;
    }

    LedgerEntry toEntry() {
        return new LedgerEntry(id, tenantId, subject, correlationId, idempotencyKey, taskClass, status,
                modelKey, provider, routingReason, fallback, promptId, promptVersion, resolvedPromptHash,
                policyVersion, inputTokens, outputTokens, cachedInputTokens, usageSource, estimatedCostUsd,
                actualCostUsd, pricingVersion, region, gatewayLatencyMs, providerLatencyMs, cacheTier,
                executionCertainty, reservationId, retentionClass, createdAt, firstTokenMs, dataSensitivity,
                toolActivity(), finishReason);
    }

    private ToolActivity toolActivity() {
        if (agentRunId == null && toolsOffered == null && toolsCalled == null) {
            return null;
        }
        return new ToolActivity(agentRunId, ToolActivity.split(toolsOffered), ToolActivity.split(toolsCalled),
                toolCallsCount == null ? 0 : toolCallsCount);
    }

    @Override
    public LedgerEntityId getId() {
        return new LedgerEntityId(id, createdAt);
    }

    @Override
    public boolean isNew() {
        return true;
    }
}

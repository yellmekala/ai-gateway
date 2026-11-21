// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.ledger;

import com.explore.aigateway.core.invocation.ExecutionCertainty;
import com.explore.aigateway.core.invocation.FinishReason;
import com.explore.aigateway.core.invocation.InvocationStatus;
import com.explore.aigateway.core.invocation.TaskClass;
import com.explore.aigateway.core.invocation.UsageSource;
import com.explore.aigateway.core.sensitivity.DataSensitivity;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One row of evidence: what was asked for, what it cost, how it ended.
 * <p>
 * There is no field for prompt or response text, and there must never be one. The ledger is
 * retained for years and read by people who have no business reading customer prompts; checksums
 * and bounded metadata are enough to prove what happened.
 * <p>
 * D1.3.1: {@code toolActivity} (null unless the step had a run id or tools) holds the agent run id, tool names
 * offered and called, and the call count; never arguments or results. {@code finishReason} is why the model
 * stopped, null on rows where no model answered.
 */
public record LedgerEntry(UUID id,
                          String tenantId,
                          String subject,
                          UUID correlationId,
                          String idempotencyKey,
                          TaskClass taskClass,
                          InvocationStatus status,
                          String modelKey,
                          String provider,
                          String routingReason,
                          boolean fallback,
                          String promptId,
                          Integer promptVersion,
                          String resolvedPromptHash,
                          String policyVersion,
                          Integer inputTokens,
                          Integer outputTokens,
                          Integer cachedInputTokens,
                          UsageSource usageSource,
                          BigDecimal estimatedCostUsd,
                          BigDecimal actualCostUsd,
                          String pricingVersion,
                          String region,
                          int gatewayLatencyMs,
                          Integer providerLatencyMs,
                          String cacheTier,
                          ExecutionCertainty executionCertainty,
                          UUID reservationId,
                          RetentionClass retentionClass,
                          Instant createdAt,
                          Integer firstTokenMs,
                          DataSensitivity dataSensitivity,
                          ToolActivity toolActivity,
                          FinishReason finishReason) {

    public LedgerEntry {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(subject, "subject");
        Objects.requireNonNull(correlationId, "correlationId");
        Objects.requireNonNull(taskClass, "taskClass");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(policyVersion, "policyVersion");
        Objects.requireNonNull(usageSource, "usageSource");
        Objects.requireNonNull(executionCertainty, "executionCertainty");
        Objects.requireNonNull(retentionClass, "retentionClass");
        Objects.requireNonNull(createdAt, "createdAt");
        if (gatewayLatencyMs < 0) {
            throw new IllegalArgumentException("gatewayLatencyMs cannot be negative");
        }
        if (firstTokenMs != null && firstTokenMs < 0) {
            throw new IllegalArgumentException("firstTokenMs cannot be negative");
        }
        if (resolvedPromptHash != null && resolvedPromptHash.length() != 64) {
            throw new IllegalArgumentException("resolvedPromptHash must be a SHA-256 hex digest");
        }
        toolActivity = toolActivity == null || toolActivity.isEmpty() ? null : toolActivity;
    }

    /**
     * The thirty-two-argument form, from before tool calling (D1.3.1): no run, no tools, no finish reason recorded.
     */
    public LedgerEntry(UUID id, String tenantId, String subject, UUID correlationId, String idempotencyKey,
                       TaskClass taskClass, InvocationStatus status, String modelKey, String provider,
                       String routingReason, boolean fallback, String promptId, Integer promptVersion,
                       String resolvedPromptHash, String policyVersion, Integer inputTokens, Integer outputTokens,
                       Integer cachedInputTokens, UsageSource usageSource, BigDecimal estimatedCostUsd,
                       BigDecimal actualCostUsd, String pricingVersion, String region, int gatewayLatencyMs,
                       Integer providerLatencyMs, String cacheTier, ExecutionCertainty executionCertainty,
                       UUID reservationId, RetentionClass retentionClass, Instant createdAt, Integer firstTokenMs,
                       DataSensitivity dataSensitivity) {
        this(id, tenantId, subject, correlationId, idempotencyKey, taskClass, status, modelKey, provider,
                routingReason, fallback, promptId, promptVersion, resolvedPromptHash, policyVersion, inputTokens,
                outputTokens, cachedInputTokens, usageSource, estimatedCostUsd, actualCostUsd, pricingVersion, region,
                gatewayLatencyMs, providerLatencyMs, cacheTier, executionCertainty, reservationId, retentionClass,
                createdAt, firstTokenMs, dataSensitivity, null, null);
    }

    /**
     * A row with no first-token time: every non-streamed path, and a stream that ended before its first content
     * chunk (plan 13.1).
     */
    public LedgerEntry(UUID id, String tenantId, String subject, UUID correlationId, String idempotencyKey,
                       TaskClass taskClass, InvocationStatus status, String modelKey, String provider,
                       String routingReason, boolean fallback, String promptId, Integer promptVersion,
                       String resolvedPromptHash, String policyVersion, Integer inputTokens, Integer outputTokens,
                       Integer cachedInputTokens, UsageSource usageSource, BigDecimal estimatedCostUsd,
                       BigDecimal actualCostUsd, String pricingVersion, String region, int gatewayLatencyMs,
                       Integer providerLatencyMs, String cacheTier, ExecutionCertainty executionCertainty,
                       UUID reservationId, RetentionClass retentionClass, Instant createdAt) {
        this(id, tenantId, subject, correlationId, idempotencyKey, taskClass, status, modelKey, provider,
                routingReason, fallback, promptId, promptVersion, resolvedPromptHash, policyVersion, inputTokens,
                outputTokens, cachedInputTokens, usageSource, estimatedCostUsd, actualCostUsd, pricingVersion, region,
                gatewayLatencyMs, providerLatencyMs, cacheTier, executionCertainty, reservationId, retentionClass,
                createdAt, null, null, null, null);
    }

    /** The thirty-one-argument form, from before the sensitivity level (13.2): the level is not recorded. */
    public LedgerEntry(UUID id, String tenantId, String subject, UUID correlationId, String idempotencyKey,
                       TaskClass taskClass, InvocationStatus status, String modelKey, String provider,
                       String routingReason, boolean fallback, String promptId, Integer promptVersion,
                       String resolvedPromptHash, String policyVersion, Integer inputTokens, Integer outputTokens,
                       Integer cachedInputTokens, UsageSource usageSource, BigDecimal estimatedCostUsd,
                       BigDecimal actualCostUsd, String pricingVersion, String region, int gatewayLatencyMs,
                       Integer providerLatencyMs, String cacheTier, ExecutionCertainty executionCertainty,
                       UUID reservationId, RetentionClass retentionClass, Instant createdAt, Integer firstTokenMs) {
        this(id, tenantId, subject, correlationId, idempotencyKey, taskClass, status, modelKey, provider,
                routingReason, fallback, promptId, promptVersion, resolvedPromptHash, policyVersion, inputTokens,
                outputTokens, cachedInputTokens, usageSource, estimatedCostUsd, actualCostUsd, pricingVersion, region,
                gatewayLatencyMs, providerLatencyMs, cacheTier, executionCertainty, reservationId, retentionClass,
                createdAt, firstTokenMs, null, null, null);
    }
}

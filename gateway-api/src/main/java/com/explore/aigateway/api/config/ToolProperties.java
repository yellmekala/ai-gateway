// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.util.List;
import java.util.Map;

/**
 * Tool calling (D1.3.1, ADR-24): which OAuth clients may offer which tool names, and the per-run limits.
 * <p>
 * {@code clients} maps a token's client id ({@code azp}, else {@code client_id}) to the tool names it may offer.
 * Empty by default: no client may offer a tool until an operator lists it. The gateway never runs a tool; the list
 * bounds what a client may ask a model to request.
 * <p>
 * {@code maxStepsPerRun} and {@code maxTokensPerRun} bound one agent run ({@code X-Agent-Run-Id}, per tenant).
 * Unset means the contract defaults, 12 steps and 40 000 tokens.
 */
@Validated
@ConfigurationProperties(prefix = "gateway.tools")
public record ToolProperties(Map<String, @Size(max = 64) List<@Pattern(regexp = "[A-Za-z0-9_-]{1,64}") String>> clients,
                             @Min(1) @Max(1000) Integer maxStepsPerRun,
                             @Min(1) Long maxTokensPerRun) {

    public ToolProperties {
        clients = clients == null ? Map.of() : Map.copyOf(clients);
    }

    public int maxSteps() {
        return maxStepsPerRun == null ? 12 : maxStepsPerRun;
    }

    public long maxTokens() {
        return maxTokensPerRun == null ? 40_000 : maxTokensPerRun;
    }
}

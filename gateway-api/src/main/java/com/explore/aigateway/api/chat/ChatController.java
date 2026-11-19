// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.chat;

import com.explore.aigateway.api.invocation.InvocationResult;
import com.explore.aigateway.api.invocation.InvocationService;
import com.explore.aigateway.api.security.TenantContextFactory;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * A governed completion. The {@code Idempotency-Key} header is mandatory: every call can cost money,
 * and a client that cannot retry safely will eventually retry unsafely.
 * <p>
 * D1.3.1 (ADR-24): {@code X-Agent-Run-Id} groups the steps of one agent run for the run limits and the ledger; it is
 * required when the request offers tools. The gateway returns the model's tool calls and never runs a tool.
 */
@RestController
@Validated
@RequestMapping("/api/v1")
public class ChatController {

    public static final String AGENT_RUN_HEADER = "X-Agent-Run-Id";

    private final InvocationService invocationService;
    private final TenantContextFactory tenants;

    public ChatController(InvocationService invocationService, TenantContextFactory tenants) {
        this.invocationService = invocationService;
        this.tenants = tenants;
    }

    @PostMapping("/chat")
    public ResponseEntity<ChatResponse> chat(
            @RequestHeader("Idempotency-Key") @Size(min = 8, max = 128) @Pattern(regexp = "[A-Za-z0-9._:-]+")
            String idempotencyKey,
            @RequestHeader(value = AGENT_RUN_HEADER, required = false) @Pattern(regexp = "[A-Za-z0-9._:-]{8,128}")
            String agentRunId,
            @Valid @RequestBody ChatRequest request) {

        ToolRequestValidator.validate(request, agentRunId);
        InvocationResult result = invocationService.invoke(tenants.current(), idempotencyKey,
                request.toCommand().inRun(agentRunId));
        return ResponseEntity.ok()
                .header("X-Correlation-Id", result.correlationId().toString())
                .body(ChatResponse.from(result));
    }
}

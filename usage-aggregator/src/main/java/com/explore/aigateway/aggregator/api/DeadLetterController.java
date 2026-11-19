// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.aggregator.api;

import com.explore.aigateway.aggregator.dlq.DeadLetter;
import com.explore.aigateway.aggregator.dlq.DeadLetterException;
import com.explore.aigateway.aggregator.dlq.DeadLetterService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The dead-letter workflow over HTTP. The acting person is the token subject, never a body field. These are
 * platform-wide operations: an entry may belong to any tenant, and the roles that reach them are platform roles.
 * Responses carry positions and reason codes, never the record.
 */
@RestController
@RequestMapping("/api/v1/admin/dlq")
public class DeadLetterController {

    private static final String TICKET = "[A-Za-z0-9-]{1,32}";

    public record ReplayRequest(@NotNull @Pattern(regexp = TICKET) String ticket) {
    }

    public record DiscardRequest(@NotNull DeadLetter.DiscardReason reason,
                                 @NotNull @Pattern(regexp = TICKET) String ticket) {
    }

    private final DeadLetterService service;

    public DeadLetterController(DeadLetterService service) {
        this.service = service;
    }

    @GetMapping
    public List<DeadLetter> list(@RequestParam Optional<DeadLetter.Status> status,
                                 @RequestParam(defaultValue = "50") int limit) {
        return service.list(status, Math.max(1, Math.min(limit, 200)));
    }

    @GetMapping("/{id}")
    public DeadLetter get(@PathVariable UUID id) {
        return service.find(id).orElseThrow(DeadLetterException::notFound);
    }

    @PostMapping("/{id}/request-replay")
    public DeadLetter requestReplay(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt,
                                    @RequestBody @Valid ReplayRequest body) {
        return service.requestReplay(id, jwt.getSubject(), body.ticket());
    }

    @PostMapping("/{id}/request-discard")
    public DeadLetter requestDiscard(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt,
                                     @RequestBody @Valid DiscardRequest body) {
        return service.requestDiscard(id, jwt.getSubject(), body.reason(), body.ticket());
    }

    @PostMapping("/{id}/approve")
    public DeadLetter approve(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        return service.approve(id, jwt.getSubject());
    }

    @PostMapping("/{id}/reject")
    public DeadLetter reject(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        return service.reject(id, jwt.getSubject());
    }
}

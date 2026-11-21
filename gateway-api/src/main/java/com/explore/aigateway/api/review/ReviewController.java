// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.review;

import com.explore.aigateway.api.error.GatewayException;
import com.explore.aigateway.api.security.TenantContextFactory;
import com.explore.aigateway.core.audit.AuditAction;
import com.explore.aigateway.core.audit.AuditEvent;
import com.explore.aigateway.core.audit.AuditStore;
import com.explore.aigateway.core.review.ReviewItem;
import com.explore.aigateway.core.review.ReviewLabel;
import com.explore.aigateway.core.review.ReviewPolicy;
import com.explore.aigateway.core.review.ReviewQueueStore;
import com.explore.aigateway.core.review.ReviewStatus;
import com.explore.aigateway.core.tenant.TenantContext;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The human review queue (D1.2.4). {@code RISK_REVIEWER} reads and decides; {@code SECURITY_AUDITOR} reads only
 * (enforced in {@code SecurityConfig}). Items hold metadata, never prompt text; a decision is a closed label, never
 * a note. A decision is audited ({@code REVIEW_DECIDED}) in the same transaction that records it.
 */
@RestController
@RequestMapping("/api/v1/review-queue")
public class ReviewController {

    public record DecisionRequest(@NotNull ReviewStatus decision, @NotNull ReviewLabel label) {
    }

    public record QueuePage(List<ReviewItem> items) {
    }

    private static final int MAX_LIMIT = 200;

    private final ReviewQueueStore queue;
    private final AuditStore audit;
    private final TenantContextFactory tenants;
    private final TransactionOperations transactions;
    private final Clock clock;

    public ReviewController(ReviewQueueStore queue, AuditStore audit, TenantContextFactory tenants,
                            TransactionOperations transactions, Clock clock) {
        this.queue = queue;
        this.audit = audit;
        this.tenants = tenants;
        this.transactions = transactions;
        this.clock = clock;
    }

    @GetMapping
    public QueuePage list(@RequestParam(required = false) ReviewStatus status,
                          @RequestParam(defaultValue = "50") int limit) {
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new GatewayException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST",
                    "limit is between 1 and " + MAX_LIMIT, null, null);
        }
        return new QueuePage(queue.list(tenants.current().tenantId(), status, limit));
    }

    @GetMapping("/{id}")
    public ReviewItem get(@PathVariable UUID id) {
        return queue.find(tenants.current().tenantId(), id).orElseThrow(() -> GatewayException.notFound("Review item"));
    }

    @PostMapping("/{id}/decision")
    public ReviewItem decide(@PathVariable UUID id, @Valid @RequestBody DecisionRequest request) {
        TenantContext reviewer = tenants.current();
        ReviewItem item = queue.find(reviewer.tenantId(), id)
                .orElseThrow(() -> GatewayException.notFound("Review item"));
        if (request.decision() == ReviewStatus.PENDING) {
            throw new GatewayException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST",
                    "A decision is APPROVED or REJECTED.", null, null);
        }
        ReviewPolicy.Refusal refusal = ReviewPolicy.check(item, reviewer.subject(), request.decision(),
                request.label());
        if (refusal != null) {
            throw refused(refusal);
        }
        Instant now = clock.instant();
        boolean recorded = Boolean.TRUE.equals(transactions.execute(tx -> {
            if (!queue.decide(reviewer.tenantId(), id, request.decision(), request.label(), reviewer.subject(), now)) {
                return false;
            }
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("ledgerId", item.ledgerId().toString());
            details.put("decision", request.decision().name());
            details.put("label", request.label().name());
            details.put("reasons", item.reasons().stream().map(Enum::name).toList());
            audit.append(new AuditEvent(UUID.randomUUID(), reviewer.tenantId(), reviewer.subject(),
                    AuditAction.REVIEW_DECIDED, "review_item", id.toString(), details, now));
            return true;
        }));
        if (!recorded) {
            throw refused(ReviewPolicy.Refusal.NOT_PENDING);
        }
        return queue.find(reviewer.tenantId(), id).orElseThrow();
    }

    private static GatewayException refused(ReviewPolicy.Refusal refusal) {
        return switch (refusal) {
            case NOT_PENDING -> new GatewayException(HttpStatus.CONFLICT, "REVIEW_ALREADY_DECIDED",
                    "This item has already been decided.", null, null);
            case SELF_REVIEW -> new GatewayException(HttpStatus.FORBIDDEN, "REVIEW_SELF_APPROVAL",
                    "The caller who made this request cannot review it.", null, null);
            case LABEL_MISMATCH -> new GatewayException(HttpStatus.UNPROCESSABLE_ENTITY, "REVIEW_LABEL_MISMATCH",
                    "APPROVED takes BENIGN or FALSE_POSITIVE; REJECTED takes PROMPT_INJECTION, SENSITIVE_DATA or "
                            + "POLICY_VIOLATION.", null, null);
        };
    }
}

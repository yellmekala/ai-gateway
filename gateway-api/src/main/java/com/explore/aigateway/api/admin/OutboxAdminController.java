// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.admin;

import com.explore.aigateway.api.config.GatewayProperties;
import com.explore.aigateway.api.error.GatewayException;
import com.explore.aigateway.api.security.TenantContextFactory;
import com.explore.aigateway.core.audit.AuditAction;
import com.explore.aigateway.core.audit.AuditEvent;
import com.explore.aigateway.core.audit.AuditStore;
import com.explore.aigateway.core.outbox.OutboxRelayStore;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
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
 * Operator view of the outbox (role {@code GATEWAY_OPERATOR}): the backlog, the poisoned rows, and requeue.
 * <p>
 * <b>Why there is no discard.</b> An outbox row is the only report of a call that was charged. Deleting one makes
 * the rollups permanently short, which is the failure the outbox exists to prevent (EVENTS.md section 9). A row
 * that cannot be published is fixed (in code, or by the payload policy being right) and requeued.
 * <p>
 * <b>Why requeue is one person, when a DLQ replay needs two.</b> A requeue republishes the gateway's own record of
 * a fact, which consumers deduplicate by event id; it cannot change a total. A DLQ replay pushes an event a
 * consumer already refused back into that consumer, possibly much later, which is why the aggregator asks for a
 * second person. Both are audited.
 */
@RestController
@Validated
@RequestMapping("/api/v1/admin/outbox")
public class OutboxAdminController {

    public record BacklogView(long pending, long poisoned, Instant oldestPending, int poisonThreshold,
                              boolean relayEnabled) {
    }

    public record RequeueView(UUID eventId, String tenantId, int attemptsBefore, String lastError, boolean requeued) {
    }

    private final OutboxRelayStore store;
    private final AuditStore audit;
    private final TenantContextFactory tenants;
    private final TransactionOperations transactions;
    private final Clock clock;
    private final GatewayProperties.Outbox.Relay relay;

    public OutboxAdminController(OutboxRelayStore store, AuditStore audit, TenantContextFactory tenants,
                                 TransactionOperations transactions, Clock clock, GatewayProperties properties) {
        this.store = store;
        this.audit = audit;
        this.tenants = tenants;
        this.transactions = transactions;
        this.clock = clock;
        this.relay = properties.outbox().relay();
    }

    @GetMapping("/backlog")
    public BacklogView backlog() {
        OutboxRelayStore.Backlog b = store.backlog(relay.poisonThreshold());
        return new BacklogView(b.pending(), b.poisoned(), b.oldestPending().orElse(null), relay.poisonThreshold(),
                relay.enabled());
    }

    @GetMapping("/poison")
    public List<OutboxRelayStore.PoisonedEvent> poisoned(@RequestParam(defaultValue = "50") @Min(1) @Max(500) int limit) {
        return store.poisoned(relay.poisonThreshold(), limit);
    }

    @PostMapping("/{eventId}/requeue")
    public RequeueView requeue(@PathVariable UUID eventId) {
        String operator = tenants.current().subject();
        Instant now = clock.instant();
        RequeueView view = transactions.execute(tx -> store.requeue(eventId, relay.poisonThreshold())
                .map(before -> {
                    Map<String, Object> details = new LinkedHashMap<>();
                    details.put("topic", before.topic());
                    details.put("eventType", before.eventType());
                    details.put("attemptsBefore", before.attempts());
                    if (before.lastError() != null) {
                        details.put("lastError", before.lastError());
                    }
                    audit.append(new AuditEvent(UUID.randomUUID(), before.tenantId(), operator,
                            AuditAction.OUTBOX_EVENT_REQUEUED, "outbox_event", eventId.toString(), details, now));
                    return new RequeueView(eventId, before.tenantId(), before.attempts(), before.lastError(), true);
                })
                .orElse(null));
        if (view == null) {
            throw new GatewayException(HttpStatus.NOT_FOUND, "OUTBOX_EVENT_NOT_POISONED",
                    "No poisoned outbox event with that id. It may be unknown, already published, or still being retried.",
                    null, null);
        }
        return view;
    }
}

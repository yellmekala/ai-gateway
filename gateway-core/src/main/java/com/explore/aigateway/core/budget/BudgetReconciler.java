// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.budget;

import com.explore.aigateway.core.audit.AuditAction;
import com.explore.aigateway.core.audit.AuditEvent;
import com.explore.aigateway.core.audit.AuditStore;
import com.explore.aigateway.core.idempotency.IdempotencyRecord;
import com.explore.aigateway.core.idempotency.IdempotencyStore;

import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Repairs what the request path cannot (FLOWS.md flow 9). Every decision writes an audit record; an
 * unknown outcome is resolved by a recorded policy decision, never silently deleted.
 * <ol>
 *   <li><b>Unprojected and past the grace period:</b> the gate refused before any provider call, so
 *       the call never ran. Released.</li>
 *   <li><b>Projected and past expiry, never settled:</b> the process stopped between the gate and
 *       settlement, most likely mid-call. Nobody knows whether the provider ran it, so the reservation
 *       is held as {@code UNKNOWN_OUTCOME} rather than released. FLOWS.md drafted a release here; the
 *       built behaviour is deliberately more conservative (ADR-15).</li>
 *   <li><b>Unknown past the policy window:</b> settled at the estimate. Conservative: the tenant may be
 *       charged for a call the provider never ran, never the reverse.</li>
 *   <li><b>Idempotency claims stuck in progress:</b> marked unknown, not released, for the same reason
 *       as step 2. Releasing them would invite a blind retry.</li>
 *   <li><b>Projections:</b> rebuilt from the authoritative rows for every recently active tenant.</li>
 * </ol>
 */
public final class BudgetReconciler {

    public record Report(int releasedUnprojected, int stranded, int unknownSettled, int claimsStranded,
                         int projectionsRebuilt, int projectionFailures) {
    }

    public static final String ACTOR = "system:reconciler";

    private final BudgetGate gate;
    private final BudgetStore store;
    private final IdempotencyStore idempotency;
    private final AuditStore audit;
    private final Duration projectionGrace;
    private final Duration unknownPolicyWindow;
    private final Duration staleClaimAfter;
    private final Consumer<Runnable> transactions;

    /**
     * @param transactions runs each repair in its own transaction, so a failure on one reservation does
     *                     not undo the others
     */
    public BudgetReconciler(BudgetGate gate, BudgetStore store, IdempotencyStore idempotency, AuditStore audit,
                            Duration projectionGrace, Duration unknownPolicyWindow, Duration staleClaimAfter,
                            Consumer<Runnable> transactions) {
        this.gate = Objects.requireNonNull(gate, "gate");
        this.store = Objects.requireNonNull(store, "store");
        this.idempotency = Objects.requireNonNull(idempotency, "idempotency");
        this.audit = Objects.requireNonNull(audit, "audit");
        this.projectionGrace = Objects.requireNonNull(projectionGrace, "projectionGrace");
        this.unknownPolicyWindow = Objects.requireNonNull(unknownPolicyWindow, "unknownPolicyWindow");
        this.staleClaimAfter = Objects.requireNonNull(staleClaimAfter, "staleClaimAfter");
        this.transactions = Objects.requireNonNull(transactions, "transactions");
    }

    public Report run(Instant now) {
        Set<String> touched = new HashSet<>();

        int released = 0;
        for (Reservation r : store.findUnprojected(now.minus(projectionGrace))) {
            transactions.accept(() -> {
                store.release(r.id(), ReservationState.RELEASED, now);
                record(r, AuditAction.BUDGET_RESERVATION_RELEASED, "projection never landed; the call never ran", now);
            });
            touched.add(r.tenantId());
            released++;
        }

        int stranded = 0;
        for (Reservation r : store.findExpired(now)) {
            transactions.accept(() -> {
                store.holdUnknown(r.id(), null);
                if (r.idempotencyKey() != null) {
                    idempotency.markStrandedUnknown(r.tenantId(), r.idempotencyKey(), now);
                }
                record(r, AuditAction.BUDGET_RESERVATION_STRANDED,
                        "expired after the gate with no settlement; outcome unknown, capacity held", now);
            });
            stranded++;
        }

        int settled = 0;
        for (Reservation r : store.findUnknownReservedBefore(now.minus(unknownPolicyWindow))) {
            transactions.accept(() -> {
                store.settle(r.id(), r.estimatedTokens(), r.estimatedCostUsd(), null, now);
                record(r, AuditAction.BUDGET_UNKNOWN_SETTLED_AT_ESTIMATE,
                        "unknown outcome past its policy window; settled at the estimate", now);
            });
            touched.add(r.tenantId());
            settled++;
        }

        int claims = 0;
        for (IdempotencyRecord claim : idempotency.markStaleInProgressUnknown(now.minus(staleClaimAfter), now)) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("reason", "claim still in progress past its window; outcome unknown");
            audit.append(new AuditEvent(UUID.randomUUID(), claim.tenantId(), ACTOR,
                    AuditAction.IDEMPOTENCY_CLAIM_STRANDED, "idempotency_record", claim.idempotencyKey(), details, now));
            claims++;
        }

        int rebuilt = 0;
        int failures = 0;
        touched.addAll(store.tenantsActiveSince(now.minus(Duration.ofDays(1))));
        for (String tenant : touched) {
            try {
                gate.rebuild(tenant, now);
                rebuilt++;
            } catch (ProjectionUnavailableException e) {
                failures++;
            }
        }
        return new Report(released, stranded, settled, claims, rebuilt, failures);
    }

    private void record(Reservation r, AuditAction action, String reason, Instant now) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("reservationId", r.id().toString());
        details.put("modelKey", r.modelKey());
        details.put("estimatedTokens", r.estimatedTokens());
        details.put("estimatedCostUsd", r.estimatedCostUsd().toPlainString());
        details.put("reason", reason);
        audit.append(new AuditEvent(UUID.randomUUID(), r.tenantId(), ACTOR, action, "budget_reservation",
                r.id().toString(), details, now));
    }
}

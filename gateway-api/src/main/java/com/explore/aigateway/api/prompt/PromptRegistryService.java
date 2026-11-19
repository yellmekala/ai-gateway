// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.prompt;

import com.explore.aigateway.api.error.GatewayException;
import com.explore.aigateway.core.audit.AuditAction;
import com.explore.aigateway.core.audit.AuditEvent;
import com.explore.aigateway.core.audit.AuditStore;
import com.explore.aigateway.core.eval.EvalRun;
import com.explore.aigateway.core.eval.EvalStore;
import com.explore.aigateway.core.outbox.OutboxEvents;
import com.explore.aigateway.core.outbox.OutboxStore;
import com.explore.aigateway.core.prompt.PromotionDecision;
import com.explore.aigateway.core.prompt.PromotionPolicy;
import com.explore.aigateway.core.prompt.PromptAuthoringPolicy;
import com.explore.aigateway.core.prompt.PromptDefinition;
import com.explore.aigateway.core.prompt.PromptDiff;
import com.explore.aigateway.core.prompt.PromptStatus;
import com.explore.aigateway.core.prompt.PromptStore;
import com.explore.aigateway.core.prompt.PromptVersion;
import com.explore.aigateway.core.tenant.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Registry use cases. The decisions are core's ({@link PromptAuthoringPolicy},
 * {@link PromotionPolicy}); this class owns the transactions around them.
 * <p>
 * <b>Promotion is one transaction</b> (TDD section 6): lock every version row of the prompt, decide
 * against what the lock returned, demote the old active version, activate the new one, write the
 * audit row and the outbox event, commit. Any failure rolls all of it back. A refusal rolls back
 * too, and is then recorded in a second, separate transaction, because the refusal is an audit
 * fact in its own right and must survive the rollback of the attempt it describes.
 */
@Service
public class PromptRegistryService {

    private static final Logger log = LoggerFactory.getLogger(PromptRegistryService.class);
    private static final String TARGET_TYPE = "prompt_version";

    private final PromptStore store;
    private final EvalStore evals;
    private final AuditStore audit;
    private final OutboxStore outbox;
    private final TransactionOperations transactions;
    private final Clock clock;

    public PromptRegistryService(PromptStore store, EvalStore evals, AuditStore audit, OutboxStore outbox,
                                 TransactionOperations transactions, Clock clock) {
        this.store = store;
        this.evals = evals;
        this.audit = audit;
        this.outbox = outbox;
        this.transactions = transactions;
        this.clock = clock;
    }

    public PromptVersion register(TenantContext caller, PromptDefinition definition) {
        Instant now = clock.instant();
        return transactions.execute(tx -> {
            // Lock first so the system-prompt check compares against a latest version that cannot
            // change underneath it. Without the lock, an owner's version could land on top of an
            // admin's concurrent system-prompt change and quietly revert it.
            List<PromptVersion> existing = store.lockVersions(caller.tenantId(), definition.promptId());
            Optional<PromptVersion> latest = existing.isEmpty()
                    ? Optional.empty()
                    : Optional.of(existing.get(existing.size() - 1));
            boolean systemChanged = PromptAuthoringPolicy.changesSystemPrompt(latest, definition);
            if (!PromptAuthoringPolicy.mayRegister(caller, latest, definition)) {
                throw new GatewayException(HttpStatus.FORBIDDEN, "SYSTEM_PROMPT_REVIEW_REQUIRED",
                        "Changing the system prompt needs the " + PromptAuthoringPolicy.ROLE_ADMIN + " role.",
                        null, null);
            }

            PromptVersion created = store.insertNextVersion(caller.tenantId(), definition, caller.subject(), now);
            Map<String, Object> details = new HashMap<>();
            details.put("version", created.version());
            details.put("checksum", created.checksum());
            details.put("systemPromptChanged", systemChanged);
            audit.append(new AuditEvent(UUID.randomUUID(), caller.tenantId(), caller.subject(),
                    AuditAction.PROMPT_REGISTERED, TARGET_TYPE, targetId(created), details, now));
            return created;
        });
    }

    public List<PromptStore.PromptSummary> list(TenantContext caller) {
        return store.listPrompts(caller.tenantId());
    }

    public List<PromptVersion> versions(TenantContext caller, String promptId) {
        List<PromptVersion> versions = store.listVersions(caller.tenantId(), promptId);
        if (versions.isEmpty()) {
            throw GatewayException.notFound("Prompt");
        }
        return versions;
    }

    public PromptVersion version(TenantContext caller, String promptId, int version) {
        return store.findVersion(caller.tenantId(), promptId, version)
                .orElseThrow(() -> GatewayException.notFound("Prompt version"));
    }

    public PromptDiff diff(TenantContext caller, String promptId, int from, int to) {
        return PromptDiff.between(version(caller, promptId, from), version(caller, promptId, to));
    }

    public PromptViews.Promotion promote(TenantContext caller, String promptId, int version,
                                         String candidateChecksum, Integer expectedActiveVersion,
                                         UUID evalRunId) {
        Instant now = clock.instant();
        Attempt attempt = transactions.execute(tx -> {
            List<PromptVersion> locked = store.lockVersions(caller.tenantId(), promptId);
            PromptVersion target = locked.stream().filter(v -> v.version() == version).findFirst()
                    .orElseThrow(() -> GatewayException.notFound("Prompt version"));
            Optional<PromptVersion> active = locked.stream().filter(v -> v.status() == PromptStatus.ACTIVE).findFirst();

            // The evidence is read inside the transaction, after the lock, scoped to the caller's tenant: another
            // tenant's run id is simply absent.
            Optional<EvalRun> evidence = evalRunId == null ? Optional.empty()
                    : evals.findRun(caller.tenantId(), evalRunId);
            PromotionDecision decision = PromotionPolicy.decide(target, active, candidateChecksum,
                    expectedActiveVersion, evalRunId, evidence);
            if (decision instanceof PromotionDecision.Refused) {
                tx.setRollbackOnly();
                return new Attempt(target, decision);
            }
            PromotionDecision.Allowed allowed = (PromotionDecision.Allowed) decision;

            // Demote before activating. The partial unique index is checked per statement, so the
            // other order would fail with two ACTIVE rows for an instant.
            active.ifPresent(current -> store.changeStatus(caller.tenantId(), current.id(), PromptStatus.ROLLED_BACK, null));
            store.activate(caller.tenantId(), target.id(), now, allowed.evalRunId());

            Map<String, Object> details = new HashMap<>();
            details.put("toVersion", target.version());
            details.put("candidateChecksum", target.checksum());
            if (allowed.evalRunId() != null) {
                details.put("evalRunId", allowed.evalRunId().toString());
            }
            if (allowed.fromVersion() != null) {
                details.put("fromVersion", allowed.fromVersion());
            }
            AuditAction action = allowed.kind() == PromotionDecision.Kind.ROLLED_BACK
                    ? AuditAction.PROMPT_ROLLED_BACK : AuditAction.PROMPT_PROMOTED;
            audit.append(new AuditEvent(UUID.randomUUID(), caller.tenantId(), caller.subject(), action, TARGET_TYPE,
                    targetId(target), details, now));
            outbox.append(OutboxEvents.promptActivated(target, allowed, caller.subject(), now));
            return new Attempt(target, decision);
        });

        if (attempt.decision() instanceof PromotionDecision.Allowed allowed) {
            return new PromptViews.Promotion(promptId, version, allowed.fromVersion(), allowed.kind(),
                    allowed.evalRunId());
        }
        PromotionDecision.Refused refused = (PromotionDecision.Refused) attempt.decision();
        recordRefusal(caller, attempt.target(), refused, evalRunId, now);
        throw refusal(refused);
    }

    private void recordRefusal(TenantContext caller, PromptVersion target, PromotionDecision.Refused refused,
                               UUID evalRunId, Instant now) {
        try {
            transactions.executeWithoutResult(tx -> {
                Map<String, Object> details = new HashMap<>();
                details.put("toVersion", target.version());
                details.put("refusalReason", refused.reason().name());
                if (evalRunId != null) {
                    details.put("evalRunId", evalRunId.toString());
                }
                if (!refused.failingCases().isEmpty()) {
                    details.put("failingCaseKeys", refused.failingCases().stream()
                            .map(f -> f.caseKey()).toList());
                }
                if (refused.activeVersion() != null) {
                    details.put("activeVersion", refused.activeVersion());
                }
                audit.append(new AuditEvent(UUID.randomUUID(), caller.tenantId(), caller.subject(),
                        AuditAction.PROMPT_PROMOTION_REFUSED, TARGET_TYPE, targetId(target), details, now));
                outbox.append(OutboxEvents.promotionRefused(target, refused, caller.subject(), now));
            });
        } catch (RuntimeException e) {
            // The caller still gets the refusal; losing its audit row is logged, not hidden.
            log.error("Could not record promotion refusal for {} v{} ({})", target.promptId(), target.version(),
                    e.getClass().getName());
        }
    }

    private static GatewayException refusal(PromotionDecision.Refused refused) {
        String message = switch (refused.reason()) {
            case CHECKSUM_MISMATCH -> "The checksum does not match this version. Promote the content you reviewed.";
            case ACTIVE_VERSION_CHANGED -> "The active version is not the one you expected; it is now "
                    + (refused.activeVersion() == null ? "none" : "v" + refused.activeVersion())
                    + ". Review again before promoting.";
            case ALREADY_ACTIVE -> "This version is already active.";
            case EVAL_REQUIRED -> "This version has never been active, so promotion needs an evaluation run. "
                    + "Evaluate it, then promote with the run's id.";
            case EVAL_RUN_NOT_FOUND -> "No evaluation run with that id exists for this tenant.";
            case EVAL_RUN_FOR_OTHER_VERSION -> "That evaluation run measured a different prompt or version.";
            case EVAL_CHECKSUM_MISMATCH -> "That evaluation run measured different content than this version. "
                    + "Evaluate this version and promote with the new run.";
            case EVAL_NOT_PERMITTED -> "The evaluation run scored below the threshold, so promotion is refused.";
        };
        GatewayException exception = new GatewayException(HttpStatus.CONFLICT, "PROMOTION_" + refused.reason().name(),
                message, null, null);
        if (refused.reason() == PromotionDecision.Refusal.EVAL_NOT_PERMITTED) {
            exception.withDetails(java.util.Map.of("failingCases", refused.failingCases()));
        }
        return exception;
    }

    private static String targetId(PromptVersion v) {
        return v.promptId() + "@" + v.version();
    }

    private record Attempt(PromptVersion target, PromotionDecision decision) {
    }
}

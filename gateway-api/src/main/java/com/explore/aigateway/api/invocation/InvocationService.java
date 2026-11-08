package com.explore.aigateway.api.invocation;

import com.explore.aigateway.api.config.GatewayProperties;
import com.explore.aigateway.api.error.GatewayException;
import com.explore.aigateway.core.idempotency.ClaimOutcome;
import com.explore.aigateway.core.idempotency.IdempotencyPolicy;
import com.explore.aigateway.core.idempotency.IdempotencyRecord;
import com.explore.aigateway.core.idempotency.IdempotencyStore;
import com.explore.aigateway.core.invocation.CompletionResult;
import com.explore.aigateway.core.invocation.ExecutionCertainty;
import com.explore.aigateway.core.invocation.GenerationSettings;
import com.explore.aigateway.core.invocation.InvocationStatus;
import com.explore.aigateway.core.invocation.Message;
import com.explore.aigateway.core.invocation.NormalizedCompletionRequest;
import com.explore.aigateway.core.invocation.RequestFingerprint;
import com.explore.aigateway.core.invocation.UsageReport;
import com.explore.aigateway.core.invocation.UsageSource;
import com.explore.aigateway.core.ledger.LedgerEntry;
import com.explore.aigateway.core.ledger.LedgerStore;
import com.explore.aigateway.core.ledger.RetentionClass;
import com.explore.aigateway.core.outbox.OutboxEvents;
import com.explore.aigateway.core.outbox.OutboxStore;
import com.explore.aigateway.core.prompt.PromptStore;
import com.explore.aigateway.core.prompt.PromptVersion;
import com.explore.aigateway.core.prompt.ResolvedPrompt;
import com.explore.aigateway.core.provider.FailureClassification;
import com.explore.aigateway.core.provider.ModelProvider;
import com.explore.aigateway.core.tenant.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Runs one governed invocation. Scope so far: idempotency, the stub provider, the ledger, and from
 * Phase 2 prompt resolution and the outbox.
 * <p>
 * The order is the design, so it is worth stating:
 * <ol>
 *   <li>Claim the idempotency key, in its own committed transaction. Nothing chargeable happens
 *       before this, and a concurrent duplicate sees the claim at once.</li>
 *   <li>Call the provider with no database transaction open. Holding a connection or a row lock
 *       across a network call is how a slow provider becomes a pool outage.</li>
 *   <li>Write the ledger row, its outbox event, and the key's terminal state in one transaction.</li>
 * </ol>
 * A prompt call is resolved before step 1. An unknown prompt or a bad variable is a client error,
 * like a malformed body: nothing was attempted, so it claims no key and writes no ledger row.
 * Every path that reaches step 3 writes exactly one ledger row. The two that never reach it, a
 * concurrent duplicate (409) and a key reused with a different body (422), are not invocations: no
 * work was attempted and nothing was charged, which is what {@code FLOWS.md} section 5 specifies.
 * <p>
 * There is no retry here. Phase 3 adds retry driven by {@link FailureClassification}; until then a
 * failure is recorded and returned, and an unknown outcome holds its key so nobody retries blind.
 */
@Service
public class InvocationService {

    private static final Logger log = LoggerFactory.getLogger(InvocationService.class);

    static final String PHASE1_MODEL_KEY = "stub-echo";
    static final String PHASE1_ROUTING_REASON = "single stub model (phase 1, no routing)";

    private final IdempotencyStore idempotencyStore;
    private final IdempotencyPolicy idempotencyPolicy;
    private final LedgerStore ledgerStore;
    private final OutboxStore outboxStore;
    private final PromptStore promptStore;
    private final ModelProvider provider;
    private final TransactionOperations transactions;
    private final Clock clock;
    private final String policyVersion;

    @Autowired
    public InvocationService(IdempotencyStore idempotencyStore,
                             IdempotencyPolicy idempotencyPolicy,
                             LedgerStore ledgerStore,
                             OutboxStore outboxStore,
                             PromptStore promptStore,
                             ModelProvider provider,
                             TransactionOperations transactions,
                             Clock clock,
                             GatewayProperties properties) {
        this(idempotencyStore, idempotencyPolicy, ledgerStore, outboxStore, promptStore, provider, transactions,
                clock, properties.policyVersion());
    }

    InvocationService(IdempotencyStore idempotencyStore,
                      IdempotencyPolicy idempotencyPolicy,
                      LedgerStore ledgerStore,
                      OutboxStore outboxStore,
                      PromptStore promptStore,
                      ModelProvider provider,
                      TransactionOperations transactions,
                      Clock clock,
                      String policyVersion) {
        this.idempotencyStore = idempotencyStore;
        this.idempotencyPolicy = idempotencyPolicy;
        this.ledgerStore = ledgerStore;
        this.outboxStore = outboxStore;
        this.promptStore = promptStore;
        this.provider = provider;
        this.transactions = transactions;
        this.clock = clock;
        this.policyVersion = policyVersion;
    }

    public InvocationResult invoke(TenantContext tenant, String idempotencyKey, InvocationCommand command) {
        Instant started = clock.instant();
        UUID correlationId = UUID.randomUUID();
        ResolvedPrompt resolved = command.prompt() == null ? null : resolvePrompt(tenant, command.prompt());
        PromptRef promptRef = PromptRef.of(resolved);
        String fingerprint = command.prompt() == null
                ? RequestFingerprint.of(command.taskClass(), command.messages(), command.settings())
                : RequestFingerprint.ofPrompt(command.taskClass(), command.prompt().promptId(),
                command.prompt().variables());

        Optional<ClaimOutcome> conflict = claim(tenant, idempotencyKey, fingerprint, started);
        if (conflict.isPresent()) {
            return resolveConflict(tenant, idempotencyKey, command, conflict.get(), correlationId, started);
        }

        List<Message> messages = resolved == null ? command.messages() : resolved.messages();
        GenerationSettings settings = resolved == null ? command.settings() : resolved.settings();
        NormalizedCompletionRequest request = new NormalizedCompletionRequest(command.taskClass(),
                PHASE1_MODEL_KEY, promptRef.id(), promptRef.version(), promptRef.hash(), messages, settings);

        Instant providerStart = clock.instant();
        CompletionResult result;
        try {
            result = provider.complete(request);
        } catch (RuntimeException failure) {
            // What we know here: the call was attempted. Whether bytes left is the adapter's call to narrow.
            FailureClassification classification = provider.classify(failure, ExecutionCertainty.UNKNOWN);
            int providerMs = millisSince(providerStart);
            UUID ledgerId = finish(tenant, idempotencyKey, command, promptRef, correlationId,
                    classification.status(), classification.certainty(), null, started, providerMs);
            log.warn("Invocation {} ended {} ({})", correlationId, classification.status(), classification.reason());
            throw failureResponse(classification, correlationId, ledgerId);
        }

        int providerMs = millisSince(providerStart);
        UUID ledgerId = finish(tenant, idempotencyKey, command, promptRef, correlationId, InvocationStatus.OK,
                result.certainty(), result.usage(), started, providerMs);
        return new InvocationResult(ledgerId, correlationId, InvocationStatus.OK, result.output(), result.usage(), null);
    }

    /**
     * The tenant's active version, rendered. A prompt that does not exist, exists only for another
     * tenant, or has no active version all get the same 404.
     */
    private ResolvedPrompt resolvePrompt(TenantContext tenant, InvocationCommand.PromptCall call) {
        PromptVersion active = promptStore.findActive(tenant.tenantId(), call.promptId())
                .orElseThrow(() -> new GatewayException(HttpStatus.NOT_FOUND, "PROMPT_NOT_FOUND",
                        "No active version of this prompt.", null, null));
        if (!active.contentIntact()) {
            // The database forbids content edits, so this means someone went around it. Refuse
            // rather than bill a call against content nobody reviewed.
            log.error("Prompt {} v{} content does not match its stored checksum", active.promptId(), active.version());
            throw new GatewayException(HttpStatus.INTERNAL_SERVER_ERROR, "PROMPT_INTEGRITY_FAILURE",
                    "The active prompt version failed its integrity check.", null, null);
        }
        return active.resolve(call.variables());
    }

    /** Empty when this request now owns the key; otherwise the outcome decided by the row that won. */
    private Optional<ClaimOutcome> claim(TenantContext tenant, String key, String fingerprint, Instant now) {
        // Two attempts: between our failed insert and our read, the winner may have released the key
        // (a NOT_SENT failure). The second insert then succeeds or finds the new winner.
        for (int attempt = 0; attempt < 2; attempt++) {
            if (idempotencyStore.tryInsert(tenant.tenantId(), key, fingerprint, now, idempotencyPolicy.expiryFor(now))) {
                return Optional.empty();
            }
            Optional<IdempotencyRecord> existing = idempotencyStore.find(tenant.tenantId(), key);
            if (existing.isPresent()) {
                return Optional.of(idempotencyPolicy.onConflict(existing.get(), fingerprint));
            }
        }
        throw new GatewayException(HttpStatus.CONFLICT, "IDEMPOTENCY_IN_PROGRESS",
                "Another request with this Idempotency-Key is being processed.", null, null);
    }

    private InvocationResult resolveConflict(TenantContext tenant, String key, InvocationCommand command,
                                             ClaimOutcome outcome, UUID correlationId, Instant started) {
        return switch (outcome) {
            case ClaimOutcome.Claimed claimed ->
                    throw new IllegalStateException("resolveConflict called for an owned claim");
            case ClaimOutcome.InProgress inProgress -> throw new GatewayException(HttpStatus.CONFLICT,
                    "IDEMPOTENCY_IN_PROGRESS", "A request with this Idempotency-Key is still being processed.",
                    correlationId, null);
            case ClaimOutcome.PreviouslyUnknown unknown -> throw new GatewayException(HttpStatus.CONFLICT,
                    "IDEMPOTENCY_UNKNOWN_OUTCOME", "The earlier request with this Idempotency-Key ended with an "
                    + "unknown outcome: the provider may have processed it. It will not be retried automatically.",
                    correlationId, unknown.existing().ledgerId());
            case ClaimOutcome.FingerprintMismatch mismatch -> throw new GatewayException(
                    HttpStatus.UNPROCESSABLE_ENTITY, "IDEMPOTENCY_KEY_REUSED",
                    "This Idempotency-Key was already used with a different request body.", correlationId, null);
            case ClaimOutcome.Completed completed -> replay(tenant, key, command, completed.existing(),
                    correlationId, started);
        };
    }

    private InvocationResult replay(TenantContext tenant, String key, InvocationCommand command,
                                    IdempotencyRecord original, UUID correlationId, Instant started) {
        Optional<LedgerEntry> originalRow = Optional.ofNullable(original.ledgerId())
                .flatMap(id -> ledgerStore.findById(tenant.tenantId(), id));
        UsageReport originalUsage = originalRow
                .filter(entry -> entry.inputTokens() != null && entry.outputTokens() != null)
                .map(entry -> new UsageReport(entry.inputTokens(), entry.outputTokens(),
                        entry.cachedInputTokens() == null ? 0 : entry.cachedInputTokens(), entry.usageSource()))
                .orElse(null);
        // The replay row names the prompt version the original call used, not whatever is active now.
        PromptRef originalPrompt = originalRow
                .map(e -> new PromptRef(e.promptId(), e.promptVersion(), e.resolvedPromptHash()))
                .orElse(PromptRef.NONE);

        UUID ledgerId = UUID.randomUUID();
        LedgerEntry row = entry(ledgerId, tenant, key, command, originalPrompt, correlationId,
                InvocationStatus.IDEMPOTENT_REPLAY, ExecutionCertainty.NOT_EXECUTED, null, started, null);
        transactions.executeWithoutResult(tx -> {
            ledgerStore.append(row);
            outboxStore.append(OutboxEvents.callRecorded(row));
        });
        return new InvocationResult(ledgerId, correlationId, InvocationStatus.IDEMPOTENT_REPLAY, null,
                originalUsage, original.ledgerId());
    }

    private UUID finish(TenantContext tenant, String key, InvocationCommand command, PromptRef prompt,
                        UUID correlationId, InvocationStatus status, ExecutionCertainty certainty,
                        UsageReport usage, Instant started, int providerMs) {
        UUID ledgerId = UUID.randomUUID();
        LedgerEntry row = entry(ledgerId, tenant, key, command, prompt, correlationId, status, certainty, usage,
                started, providerMs);
        Instant now = clock.instant();
        transactions.executeWithoutResult(tx -> {
            ledgerStore.append(row);
            outboxStore.append(OutboxEvents.callRecorded(row));
            switch (idempotencyPolicy.actionFor(status)) {
                case COMPLETE -> idempotencyStore.markCompleted(tenant.tenantId(), key, ledgerId, now);
                case MARK_UNKNOWN -> idempotencyStore.markUnknown(tenant.tenantId(), key, ledgerId, now);
                case RELEASE -> idempotencyStore.release(tenant.tenantId(), key);
            }
        });
        return ledgerId;
    }

    private LedgerEntry entry(UUID ledgerId, TenantContext tenant, String key, InvocationCommand command,
                              PromptRef prompt, UUID correlationId, InvocationStatus status,
                              ExecutionCertainty certainty, UsageReport usage, Instant started, Integer providerMs) {
        boolean replay = status == InvocationStatus.IDEMPOTENT_REPLAY;
        return new LedgerEntry(ledgerId, tenant.tenantId(), tenant.subject(), correlationId, key,
                command.taskClass(), status,
                PHASE1_MODEL_KEY, provider.id().name(), replay ? null : PHASE1_ROUTING_REASON, false,
                prompt.id(), prompt.version(), prompt.hash(), policyVersion,
                usage == null ? null : usage.inputTokens(),
                usage == null ? null : usage.outputTokens(),
                usage == null ? null : usage.cachedInputTokens(),
                usage == null ? UsageSource.ESTIMATED : usage.source(),
                null, null, null, null,
                millisSince(started), providerMs, null, certainty, null, RetentionClass.STANDARD, clock.instant());
    }

    private static GatewayException failureResponse(FailureClassification c, UUID correlationId, UUID ledgerId) {
        return switch (c.status()) {
            case NOT_SENT, RETRYABLE_FAILURE -> new GatewayException(HttpStatus.SERVICE_UNAVAILABLE,
                    c.status().name(), "The model provider could not be reached. Nothing was processed; "
                    + "it is safe to retry with the same Idempotency-Key.", correlationId, ledgerId);
            case PROVIDER_CONTRACT_FAILURE -> new GatewayException(HttpStatus.BAD_GATEWAY, c.status().name(),
                    "The model provider returned a response that does not match the contract.", correlationId,
                    ledgerId);
            case UNKNOWN_OUTCOME, PARTIAL_STREAM -> new GatewayException(HttpStatus.GATEWAY_TIMEOUT,
                    c.status().name(), "The provider did not answer in time after the request was sent. It may "
                    + "have processed it, so the gateway will not retry. Check this invocation before resubmitting.",
                    correlationId, ledgerId);
            default -> throw new IllegalStateException("Unexpected failure status " + c.status());
        };
    }

    /** Prompt identity as the ledger records it; all null for a call that sent raw messages. */
    private record PromptRef(String id, Integer version, String hash) {

        static final PromptRef NONE = new PromptRef(null, null, null);

        static PromptRef of(ResolvedPrompt resolved) {
            return resolved == null ? NONE
                    : new PromptRef(resolved.promptId(), resolved.version(), resolved.resolvedChecksum());
        }
    }

    private int millisSince(Instant start) {
        long ms = Duration.between(start, clock.instant()).toMillis();
        return (int) Math.max(0, Math.min(ms, Integer.MAX_VALUE));
    }
}

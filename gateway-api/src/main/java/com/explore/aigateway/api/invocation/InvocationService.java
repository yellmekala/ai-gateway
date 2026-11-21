// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.invocation;

import com.explore.aigateway.api.config.GatewayProperties;
import com.explore.aigateway.api.error.GatewayException;
import com.explore.aigateway.api.resilience.ModelGuards;
import com.explore.aigateway.api.telemetry.InvocationTracing;
import com.explore.aigateway.api.telemetry.StreamTimings;
import com.explore.aigateway.core.budget.BudgetGate;
import com.explore.aigateway.core.budget.BudgetUsage;
import com.explore.aigateway.core.budget.GovernanceUnavailableException;
import com.explore.aigateway.core.budget.Reservation;
import com.explore.aigateway.core.budget.ReservationState;
import com.explore.aigateway.core.cache.CacheIdentity;
import com.explore.aigateway.core.cache.CacheKeys;
import com.explore.aigateway.core.cache.CacheTier;
import com.explore.aigateway.core.cache.CachedResponse;
import com.explore.aigateway.core.cache.ResponseCache;
import com.explore.aigateway.core.cache.SemanticCache;
import com.explore.aigateway.core.concurrency.TenantConcurrencyLimiter;
import com.explore.aigateway.core.cost.UsageAttribution;
import com.explore.aigateway.core.idempotency.ClaimOutcome;
import com.explore.aigateway.core.idempotency.IdempotencyPolicy;
import com.explore.aigateway.core.idempotency.IdempotencyRecord;
import com.explore.aigateway.core.idempotency.IdempotencyStore;
import com.explore.aigateway.core.invocation.CompletionResult;
import com.explore.aigateway.core.invocation.ExecutionCertainty;
import com.explore.aigateway.core.invocation.GenerationSettings;
import com.explore.aigateway.core.invocation.InvocationStatus;
import com.explore.aigateway.core.invocation.Message;
import com.explore.aigateway.core.invocation.MessageRole;
import com.explore.aigateway.core.invocation.NormalizedCompletionRequest;
import com.explore.aigateway.core.invocation.RequestFingerprint;
import com.explore.aigateway.core.invocation.UsageReport;
import com.explore.aigateway.core.ledger.LedgerEntry;
import com.explore.aigateway.core.ledger.LedgerStore;
import com.explore.aigateway.core.ledger.RetentionClass;
import com.explore.aigateway.core.outbox.OutboxEvents;
import com.explore.aigateway.core.outbox.OutboxStore;
import com.explore.aigateway.core.prompt.PromptStore;
import com.explore.aigateway.core.prompt.PromptVersion;
import com.explore.aigateway.core.prompt.ResolvedPrompt;
import com.explore.aigateway.core.provider.FailureClassification;
import com.explore.aigateway.core.provider.ProviderExecutor;
import com.explore.aigateway.core.ratelimit.TenantRateLimiter;
import com.explore.aigateway.core.security.RequestScreen;
import com.explore.aigateway.core.security.RiskAction;
import com.explore.aigateway.core.security.SecurityAuditEntry;
import com.explore.aigateway.core.stream.StreamSettlement;
import com.explore.aigateway.core.routing.ModelRouter;
import com.explore.aigateway.core.routing.NoEligibleModelException;
import com.explore.aigateway.core.routing.SensitivityBlockedException;
import com.explore.aigateway.core.sensitivity.DataSensitivity;
import com.explore.aigateway.core.routing.RoutedModel;
import com.explore.aigateway.core.tenant.TenantContext;
import com.explore.aigateway.core.tokens.TokenEstimator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import com.explore.aigateway.core.invocation.FinishReason;
import com.explore.aigateway.core.invocation.ToolCall;
import com.explore.aigateway.core.ledger.ToolActivity;
import com.explore.aigateway.core.routing.ToolsNotSupportedException;
import com.explore.aigateway.core.tools.AgentRunStore;
import com.explore.aigateway.core.tools.ToolGovernance;
import com.explore.aigateway.core.review.ReviewItem;
import com.explore.aigateway.core.review.ReviewPolicy;
import com.explore.aigateway.core.review.ReviewQueueStore;
import com.explore.aigateway.core.review.ReviewReason;

/**
 * Runs one governed invocation. The order is the design (FLOWS.md flows 1 to 5), so it is stated:
 * <ol>
 *   <li>Per-tenant rate limit, before anything is written: a flood costs no database rows.</li>
 *   <li>Claim the idempotency key in its own committed transaction.</li>
 *   <li><b>Screening:</b> injection risk is judged on the text as sent, then structured identifiers are
 *       masked. A blocked request ends here (RISK_BLOCKED). Everything after this point, including the
 *       cache key and the provider call, sees only the masked text.</li>
 *   <li>Select the model from the catalogue. Routing comes before the cache because the model is
 *       part of the cache key; it reads only the catalogue.</li>
 *   <li><b>Budget eligibility, before the cache.</b> A tenant over a hard limit is told so even when
 *       the answer would have been free.</li>
 *   <li>Exact cache (L1, then L2), then the semantic cache if this tenant and task class opted in. A
 *       hit takes no reservation. A cache failure is a miss marked DEGRADED: the cache fails open.</li>
 *   <li>Tenant concurrency cap.</li>
 *   <li><b>Reservation, after the miss and immediately before the call:</b> Postgres
 *       {@code FOR UPDATE}, commit, synchronous projection to Redis. If the projection fails the
 *       provider is never called (GOVERNANCE_UNAVAILABLE): budget fails closed.</li>
 *   <li>The provider call, behind the per-model bulkhead and breaker, with classification-driven
 *       retry; then failover to a fallback-eligible model, only after NOT_SENT or an exhausted
 *       RETRYABLE_FAILURE. Never after an unknown outcome (ADR-12).</li>
 *   <li>One transaction: ledger row, outbox event, reservation settled, released or held, and the
 *       key's terminal state. Then, best effort, the budget projection and the cache write.</li>
 * </ol>
 * No database transaction is open during the provider call. Every path that claims a key writes
 * exactly one ledger row.
 * <p>
 * <b>Agent tool steps (D1.3.1, ADR-24).</b> A request that offers tools is checked against the calling client's
 * tool allow-list (403) and, with an {@code X-Agent-Run-Id}, against the run's step and token limits (429), before
 * the key is claimed, like the rate limit: refusals that write no row. Its TOOL turns are screened and masked like
 * USER turns. It routes only to a model that declares tool calling (422 otherwise), never reads or writes a cache,
 * and fails over only to a tool-capable model. Its row records the run id, the tool names offered and called and the
 * call count; never arguments or results. The gateway never runs a tool.
 * <p>
 * Each call is one {@code gateway.invocation} span (Phase 10), tagged from its ledger row when the row is written;
 * the cache lookup, the reservation, every provider attempt and the ledger write are its children. Identifiers and
 * enums only: see {@link InvocationTracing}.
 */
@Service
public class InvocationService {

    private static final Logger log = LoggerFactory.getLogger(InvocationService.class);

    private final IdempotencyStore idempotencyStore;
    private final IdempotencyPolicy idempotencyPolicy;
    private final LedgerStore ledgerStore;
    private final OutboxStore outboxStore;
    private final PromptStore promptStore;
    private final ModelRouter router;
    private final ProviderRegistry providers;
    private final ProviderExecutor executor;
    private final TokenEstimator estimator;
    private final TransactionOperations transactions;
    private final Clock clock;
    private final String policyVersion;
    private final Governance g;
    private final InvocationTracing tracing;
    private final StreamTimings streamTimings;
    private ReviewQueueStore reviewQueue = ReviewQueueStore.NONE;
    private ToolGovernance tools = ToolGovernance.denyAll();

    @Autowired
    public InvocationService(IdempotencyStore idempotencyStore, IdempotencyPolicy idempotencyPolicy,
                             LedgerStore ledgerStore, OutboxStore outboxStore, PromptStore promptStore,
                             ModelRouter router, ProviderRegistry providers, ProviderExecutor executor,
                             TokenEstimator estimator, TransactionOperations transactions, Clock clock,
                             GatewayProperties properties, Governance governance, InvocationTracing tracing,
                             StreamTimings streamTimings) {
        this(idempotencyStore, idempotencyPolicy, ledgerStore, outboxStore, promptStore, router, providers, executor,
                estimator, transactions, clock, properties.policyVersion(), governance, tracing, streamTimings);
    }

    InvocationService(IdempotencyStore idempotencyStore, IdempotencyPolicy idempotencyPolicy, LedgerStore ledgerStore,
                      OutboxStore outboxStore, PromptStore promptStore, ModelRouter router, ProviderRegistry providers,
                      ProviderExecutor executor, TokenEstimator estimator, TransactionOperations transactions,
                      Clock clock, String policyVersion, Governance governance) {
        this(idempotencyStore, idempotencyPolicy, ledgerStore, outboxStore, promptStore, router, providers, executor,
                estimator, transactions, clock, policyVersion, governance, InvocationTracing.NOOP);
    }

    InvocationService(IdempotencyStore idempotencyStore, IdempotencyPolicy idempotencyPolicy, LedgerStore ledgerStore,
                      OutboxStore outboxStore, PromptStore promptStore, ModelRouter router, ProviderRegistry providers,
                      ProviderExecutor executor, TokenEstimator estimator, TransactionOperations transactions,
                      Clock clock, String policyVersion, Governance governance, InvocationTracing tracing) {
        this(idempotencyStore, idempotencyPolicy, ledgerStore, outboxStore, promptStore, router, providers, executor,
                estimator, transactions, clock, policyVersion, governance, tracing, StreamTimings.NONE);
    }

    InvocationService(IdempotencyStore idempotencyStore, IdempotencyPolicy idempotencyPolicy, LedgerStore ledgerStore,
                      OutboxStore outboxStore, PromptStore promptStore, ModelRouter router, ProviderRegistry providers,
                      ProviderExecutor executor, TokenEstimator estimator, TransactionOperations transactions,
                      Clock clock, String policyVersion, Governance governance, InvocationTracing tracing,
                      StreamTimings streamTimings) {
        this.streamTimings = streamTimings;
        this.idempotencyStore = idempotencyStore;
        this.idempotencyPolicy = idempotencyPolicy;
        this.ledgerStore = ledgerStore;
        this.outboxStore = outboxStore;
        this.promptStore = promptStore;
        this.router = router;
        this.providers = providers;
        this.executor = executor;
        this.estimator = estimator;
        this.transactions = transactions;
        this.clock = clock;
        this.policyVersion = policyVersion;
        this.g = governance;
        this.tracing = tracing;
    }

    /** The per-request facts every ledger row needs. */
    private record Call(TenantContext tenant, String key, InvocationCommand command, PromptRef prompt,
                        UUID correlationId, Instant started, InvocationTracing.Invocation span,
                        SecurityState security, ToolState tools) {

        Call(TenantContext tenant, String key, InvocationCommand command, PromptRef prompt, UUID correlationId,
             Instant started, InvocationTracing.Invocation span) {
            this(tenant, key, command, prompt, correlationId, started, span, new SecurityState(),
                    new ToolState(command));
        }
    }

    /**
     * D1.3.1: what the row records about an agent step. Set from the command, then from the model's answer once there
     * is one. Names and counts only.
     */
    private static final class ToolState {
        final String runId;
        ToolActivity activity;
        FinishReason finishReason;

        ToolState(InvocationCommand command) {
            this.runId = command.agentRunId();
            this.activity = runId == null && !command.offersTools() ? null
                    : ToolActivity.offered(runId, command.toolNames());
        }

        void answered(CompletionResult result) {
            finishReason = result.finishReason();
            if (activity != null) {
                activity = activity.withCalls(result.toolCalls().stream().map(ToolCall::name).toList());
            }
        }
    }

    /** What screening found, carried to the single transaction that writes the ledger row. */
    private static final class SecurityState {
        final List<SecurityAuditEntry> audit = new ArrayList<>();
        String riskAction;
        /** D1.2.4: what the screen decided (ALLOW, ANNOTATE, BLOCK) and its score, for the review queue only. */
        String screenAction;
        java.math.BigDecimal riskScore;
        /** Null until the request has been classified; a row written before that carries none (13.2). */
        DataSensitivity sensitivity;
    }

    /** What the steps shared by a plain call and a stream leave behind: finished already, or ready to call. */
    private sealed interface Prepared {

        record Finished(InvocationResult result) implements Prepared {
        }

        /** Everything the provider step needs, plus the tenant's concurrency permit, held until closed. */
        record Ready(Call call, RoutedModel routed, NormalizedCompletionRequest request, List<Message> messages,
                     GenerationSettings settings, UsageAttribution unspent, String cacheTier, String cacheKey,
                     SemanticProbe probe, TenantConcurrencyLimiter.Permit permit) implements Prepared, AutoCloseable {

            @Override
            public void close() {
                permit.close();
            }
        }
    }

    public InvocationResult invoke(TenantContext tenant, String idempotencyKey, InvocationCommand command) {
        InvocationTracing.Invocation span = tracing.start(command.taskClass(), false);
        try (var scope = span.open()) {
            Prepared prepared = prepare(tenant, idempotencyKey, command, false, span);
            if (prepared instanceof Prepared.Finished finished) {
                return finished.result();
            }
            try (Prepared.Ready ready = (Prepared.Ready) prepared) {
                return reserveAndCall(ready.call(), ready.routed(), ready.request(), ready.messages(),
                        ready.settings(), ready.unspent(), ready.cacheTier(), ready.cacheKey(), ready.probe());
            }
        } catch (RuntimeException e) {
            span.failed(e);
            throw e;
        } finally {
            span.end();
        }
    }

    /**
     * Steps 1 to 7 of the class comment. A stream takes the same steps, with two differences: it needs a model
     * that can stream, and it neither reads nor writes the caches (a stream's text exists only as it is sent, so
     * there is no whole answer to look up or to store).
     */
    private Prepared prepare(TenantContext tenant, String idempotencyKey, InvocationCommand command,
                             boolean streaming, InvocationTracing.Invocation span) {
        Instant started = clock.instant();
        UUID correlationId = UUID.randomUUID();
        span.correlationId(correlationId);
        TenantRateLimiter.Decision rate = g.rateLimiter().tryAcquire(tenant.tenantId());
        if (!rate.allowed()) {
            // Before the claim and before any write: a flood of refusals must not become a flood of rows.
            throw new GatewayException(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED",
                    "This tenant is sending requests faster than its rate limit. Nothing was processed; retry "
                            + "after the interval.", correlationId, null).retryAfter(rate.retryAfterSeconds());
        }
        if (command.offersTools()) {
            // D1.3.1: before the claim and before any write, like the rate limit. Names only; never the schemas.
            List<String> refused = tools.allowList().notAllowed(tenant.clientId(), command.toolNames());
            if (!refused.isEmpty()) {
                throw new GatewayException(HttpStatus.FORBIDDEN, "TOOL_NOT_ALLOWED",
                        refused.size() + " offered tool name(s) are not on this client's tool allow-list. Nothing "
                                + "was processed.", correlationId, null)
                        .withDetails(java.util.Map.of("tools", refused));
            }
        }
        ResolvedPrompt resolved = command.prompt() == null ? null : resolvePrompt(tenant, command.prompt());
        PromptRef promptRef = PromptRef.of(resolved);
        // Bound to the caller's subject: the same key and body from another user of the tenant is a key reuse (422),
        // never a replay of that user's call (security review).
        String fingerprint = RequestFingerprint.forCaller(tenant.subject(), command.prompt() == null
                ? RequestFingerprint.of(command.taskClass(), command.messages(), command.settings(), command.tools())
                : RequestFingerprint.ofPrompt(command.taskClass(), command.prompt().promptId(),
                command.prompt().variables()));

        boolean stepCounted = admitAgentStep(tenant, idempotencyKey, command, correlationId, started);
        Optional<ClaimOutcome> conflict;
        try {
            conflict = claim(tenant, idempotencyKey, fingerprint, started);
        } catch (RuntimeException e) {
            returnAgentStep(tenant, command, stepCounted);
            throw e;
        }
        if (conflict.isPresent()) {
            // A replay or a conflict is not a new step of the run.
            returnAgentStep(tenant, command, stepCounted);
            return new Prepared.Finished(resolveConflict(tenant, idempotencyKey, command, conflict.get(),
                    correlationId, started, span));
        }
        Call call = new Call(tenant, idempotencyKey, command, promptRef, correlationId, started, span);

        List<Message> rawMessages = resolved == null ? command.messages() : resolved.messages();
        GenerationSettings settings = resolved == null ? command.settings() : resolved.settings();

        // Screening judges what was sent, then masks. A registry prompt is screened after rendering, so
        // untrusted variable values are covered. From here on only the masked messages exist.
        RequestScreen.Result screened = g.screen().screen(tenant.tenantId(), tenant.subject(), correlationId,
                rawMessages, clock.instant());
        call.security().audit.addAll(screened.audit());
        call.security().screenAction = screened.action().name();
        call.security().riskScore = screened.riskScore();
        if (screened.action() == RiskAction.BLOCK) {
            throw riskBlocked(call, screened);
        }
        if (screened.action() == RiskAction.ANNOTATE) {
            call.security().riskAction = RiskAction.ANNOTATE.name();
        }
        List<Message> messages = screened.messages();
        // ADR-20: the level comes from what the detectors found (types and counts), never from the text, and it is
        // fixed here, before the cache and the router, so both see it.
        DataSensitivity level = g.sensitivity().classify(tenant.tenantId(), screened.maskCounts());
        call.security().sensitivity = level;
        RoutedModel routed;
        try {
            routed = streaming ? router.routeForStream(messages, settings, clock.instant(), level)
                    : command.offersTools() ? router.routeForTools(messages, settings, clock.instant(), level)
                    : router.route(messages, settings, clock.instant(), level);
        } catch (SensitivityBlockedException blocked) {
            throw sensitivityBlocked(call, Route.unrouted(blocked), UsageAttribution.notCharged(), blocked.reasons());
        } catch (ToolsNotSupportedException noTools) {
            // D1.3.1: written like "no eligible model" (nothing sent, key released), answered as the caller's problem.
            UUID ledgerId = finish(call, InvocationStatus.PROVIDER_CONTRACT_FAILURE, ExecutionCertainty.NOT_EXECUTED,
                    Route.unrouted(noTools), UsageAttribution.notCharged(), null, null, null);
            log.warn("Invocation {} found no tool-capable model: {}", correlationId, noTools.reasons());
            throw new GatewayException(HttpStatus.UNPROCESSABLE_ENTITY, "TOOLS_NOT_SUPPORTED",
                    "No configured model that can serve this request supports tool calling. Nothing was sent.",
                    correlationId, ledgerId);
        } catch (NoEligibleModelException noModel) {
            UUID ledgerId = finish(call, InvocationStatus.PROVIDER_CONTRACT_FAILURE, ExecutionCertainty.NOT_EXECUTED,
                    Route.unrouted(noModel), UsageAttribution.notCharged(), null, null, null);
            log.warn("Invocation {} found no eligible model: {}", correlationId, noModel.reasons());
            throw new GatewayException(HttpStatus.SERVICE_UNAVAILABLE, "NO_ELIGIBLE_MODEL",
                    "No configured model can take this request: " + String.join("; ", noModel.reasons()),
                    correlationId, ledgerId);
        }
        Route route = Route.of(routed, 1, false);
        UsageAttribution unspent = UsageAttribution.forOutcome(routed, ExecutionCertainty.NOT_EXECUTED, null, null,
                estimator);

        // Budget eligibility comes before the cache: quota is never silently elastic for cached traffic.
        BudgetGate.Eligibility eligibility;
        try {
            eligibility = g.budget().eligibility(tenant.tenantId(), clock.instant());
        } catch (GovernanceUnavailableException e) {
            throw governanceUnavailable(call, route, unspent, null, null, e);
        }
        if (eligibility instanceof BudgetGate.Eligibility.Blocked blocked) {
            throw budgetBlocked(call, route, unspent, null, blocked.resetsAt());
        }

        NormalizedCompletionRequest request = request(command, routed, promptRef, messages, settings);
        String cacheKey = CacheKeys.exact(CacheIdentity.of(tenant.tenantId(), request, policyVersion, level));
        boolean degraded = false;
        try {
            // An evaluation call is a measurement: a cached answer from an earlier run would hide what the
            // model says now, so evaluation neither reads nor writes the caches.
            // D1.3.1: an agent step is a decision on fresh tool results; it is never answered from a cache.
            Optional<ResponseCache.Hit> hit = streaming || evaluation(command) || command.offersTools()
                    ? Optional.empty()
                    : tracing.step("gateway.cache.lookup", () -> {
                        Optional<ResponseCache.Hit> found = g.cache().get(tenant.tenantId(), cacheKey);
                        tracing.tagCurrent("gateway.cache.result",
                                found.map(h -> "hit_" + h.tier().name().toLowerCase()).orElse("miss"));
                        return found;
                    });
            if (hit.isPresent()) {
                return new Prepared.Finished(cacheHit(call, route, unspent, hit.get().response(), hit.get().tier(),
                        InvocationStatus.CACHE_HIT_EXACT));
            }
        } catch (RuntimeException e) {
            degraded = true;
            log.warn("Invocation {}: exact cache unavailable, continuing without it ({})", correlationId,
                    e.getClass().getSimpleName());
        }

        SemanticProbe probe = null;
        // Never for a registry prompt. A template with variables is the case similarity gets wrong: the
        // template dominates the embedding, so the nearest stored request is almost always the same
        // template with a different account, amount or month. Measured in docs/HNSW_SWEEP.md: at no
        // threshold from 0.80 to 0.99 was more than 2.2 percent of hits the same question. The exact
        // cache, keyed by the resolved prompt checksum, still serves a genuine repeat.
        if (!streaming && command.prompt() == null && !command.offersTools() && level != DataSensitivity.RESTRICTED
                && g.semanticPolicy().appliesTo(tenant.tenantId(), command.taskClass())) {
            try {
                probe = SemanticProbe.of(g, tenant, request, policyVersion, level);
                Optional<SemanticCache.Hit> hit = g.semanticCache().lookup(probe.query(routed.model().modelKey(),
                        g.semanticPolicy().thresholdFor(tenant.tenantId()), command));
                if (hit.isPresent()) {
                    return new Prepared.Finished(cacheHit(call, route, unspent, hit.get().response(),
                            CacheTier.SEMANTIC, InvocationStatus.CACHE_HIT_SEMANTIC));
                }
            } catch (RuntimeException e) {
                degraded = true;
                probe = null;
                log.warn("Invocation {}: semantic cache unavailable, continuing without it ({})", correlationId,
                        e.getClass().getSimpleName());
            }
        }
        String cacheTier = degraded ? CacheTier.DEGRADED.name() : null;

        Optional<TenantConcurrencyLimiter.Permit> permit = g.tenantLimiter().tryAcquire(tenant.tenantId());
        if (permit.isEmpty()) {
            UUID ledgerId = finish(call, InvocationStatus.NOT_SENT, ExecutionCertainty.NOT_EXECUTED,
                    route.withReason("tenant concurrency cap"), unspent, cacheTier, null, null);
            throw new GatewayException(HttpStatus.TOO_MANY_REQUESTS, "TENANT_CONCURRENCY_LIMIT",
                    "Too many calls in flight for this tenant. Nothing was sent; retry with the same Idempotency-Key.",
                    correlationId, ledgerId).retryAfter(1);
        }
        return new Prepared.Ready(call, routed, request, messages, settings, unspent, cacheTier, cacheKey, probe,
                permit.get());
    }

    private InvocationResult reserveAndCall(Call call, RoutedModel routed, NormalizedCompletionRequest request,
                                            List<Message> messages, GenerationSettings settings,
                                            UsageAttribution unspent, String cacheTier, String cacheKey,
                                            SemanticProbe probe) {
        DataSensitivity level = call.security().sensitivity;
        List<RoutedModel> fallbacks = router.fallbacksAfter(routed, messages, settings, clock.instant(), level,
                call.command().offersTools());
        // Hold enough for the most expensive model the call may end up on.
        List<RoutedModel> candidates = new ArrayList<>(fallbacks);
        candidates.add(routed);
        RoutedModel costliest = candidates.stream()
                .max(Comparator.comparing(r -> r.estimatedCost().amountUsd())).orElse(routed);
        Route route = Route.of(routed, 1, false);

        Reservation reservation = admit(call, routed, costliest, route, unspent, cacheTier);

        // Provider call; failover only on outcomes that provably did not run.
        RoutedModel used = routed;
        NormalizedCompletionRequest usedRequest = request;
        ProviderExecutor.Outcome outcome = executor.execute(guarded(routed), request);
        String failoverFrom = null;
        if (outcome instanceof ProviderExecutor.Outcome.Failed first && first.classification().retryPermitted()) {
            for (RoutedModel fallback : fallbacks) {
                if (Duration.between(call.started(), clock.instant()).compareTo(g.callDeadline()) >= 0) {
                    break;
                }
                failoverFrom = routed.model().modelKey() + " (" + first.classification().status() + ": "
                        + first.classification().reason() + ")";
                used = fallback;
                usedRequest = request(call.command(), fallback, call.prompt(), messages, settings);
                outcome = executor.execute(guarded(fallback), usedRequest);
                if (!(outcome instanceof ProviderExecutor.Outcome.Failed f) || !f.classification().retryPermitted()) {
                    break;
                }
            }
        }
        boolean fallback = failoverFrom != null;
        Route usedRoute = fallback
                ? Route.of(used, outcome.attempts(), true).withReason("fallback from " + failoverFrom)
                : Route.of(used, outcome.attempts(), false);

        switch (outcome) {
            case ProviderExecutor.Outcome.Succeeded ok -> {
                CompletionResult result = ok.result();
                UsageAttribution usage = UsageAttribution.forOutcome(used, result.certainty(), result.usage(),
                        result.output(), estimator);
                if (!unofferedCalls(call.command(), result).isEmpty()) {
                    // The model asked for a tool nobody offered. It ran and is charged, but the call is not handed
                    // to the caller: the gateway returns calls only to offered, allow-listed tools. The row keeps
                    // the finish reason and no called names (an unoffered name is not an allow-listed identifier).
                    call.tools().finishReason = result.finishReason();
                    FailureClassification c = new FailureClassification(InvocationStatus.PROVIDER_CONTRACT_FAILURE,
                            ExecutionCertainty.EXECUTED, "tool call for a tool that was not offered");
                    UUID ledgerId = finish(call, c.status(), c.certainty(), usedRoute.withReason(c.reason()), usage,
                            cacheTier, reservation, ok.lastAttemptMs());
                    log.warn("Invocation {} ended {}: {} tool call(s) named a tool that was not offered",
                            call.correlationId(), c.status(), unofferedCalls(call.command(), result).size());
                    throw failureResponse(c, call.correlationId(), ledgerId);
                }
                call.tools().answered(result);
                InvocationStatus status = fallback ? InvocationStatus.FALLBACK_OK : InvocationStatus.OK;
                UUID ledgerId = finish(call, status, result.certainty(), usedRoute, usage, cacheTier, reservation,
                        ok.lastAttemptMs());
                if (!call.command().offersTools()) {
                    remember(call, usedRequest, used, result.output(), fallback ? null : cacheKey,
                            fallback ? null : probe);
                }
                return new InvocationResult(ledgerId, call.correlationId(), status, result.output(), usage.asReport(),
                        null, cacheTier, call.security().riskAction, call.security().sensitivity, null,
                        result.finishReason(), result.toolCalls());
            }
            case ProviderExecutor.Outcome.Failed failed -> {
                FailureClassification c = failed.classification();
                UsageAttribution usage = UsageAttribution.forOutcome(used, c.certainty(), null, null, estimator);
                // The cleared models could not send, and a model that would have served was left out only because
                // it is not cleared: that is the refusal ADR-20 promises, not a failover to an uncleared model.
                // Only before anything was sent; a failure after a send keeps its own status.
                if (c.status() == InvocationStatus.NOT_SENT && router.failoverNarrowedBySensitivity(routed, messages,
                        settings, clock.instant(), level)) {
                    UUID blockedId = finish(call, InvocationStatus.SENSITIVITY_BLOCKED, c.certainty(),
                            usedRoute.withReason("no cleared model could send: " + c.reason()), usage, cacheTier,
                            reservation, failed.lastAttemptMs());
                    log.warn("Invocation {} refused: no model cleared for {} data could send ({})",
                            call.correlationId(), level, c.reason());
                    throw sensitivityBlockedResponse(call.correlationId(), blockedId, level);
                }
                UUID ledgerId = finish(call, c.status(), c.certainty(), usedRoute, usage, cacheTier, reservation,
                        failed.lastAttemptMs());
                log.warn("Invocation {} ended {} after {} attempt(s) on {} ({})", call.correlationId(), c.status(),
                        failed.attempts(), used.model().modelKey(), c.reason());
                throw failureResponse(c, call.correlationId(), ledgerId);
            }
        }
    }

    /** The reservation step: Postgres first, then the Redis projection, and only then may a provider be called. */
    private Reservation admit(Call call, RoutedModel routed, RoutedModel costliest, Route route,
                              UsageAttribution unspent, String cacheTier) {
        return tracing.step("gateway.budget.reserve", () -> reserve(call, routed, costliest, route, unspent,
                cacheTier));
    }

    private Reservation reserve(Call call, RoutedModel routed, RoutedModel costliest, Route route,
                                UsageAttribution unspent, String cacheTier) {
        try {
            BudgetGate.Admission admission = g.budget().admit(call.tenant().tenantId(), call.key(),
                    routed.model().modelKey(), (long) costliest.estimatedInputTokens() + costliest.outputCeiling(),
                    costliest.estimatedCost().amountUsd(), clock.instant());
            if (admission instanceof BudgetGate.Admission.Blocked blocked) {
                throw budgetBlocked(call, route, unspent, cacheTier, blocked.resetsAt());
            }
            return ((BudgetGate.Admission.Admitted) admission).reservation();
        } catch (GovernanceUnavailableException e) {
            throw governanceUnavailable(call, route, unspent, cacheTier, e.reservationId(), e);
        }
    }

    // ---------------------------------------------------------------------------------------------------
    // Streaming (Phase 7, FLOWS.md flow 7)

    /** Either a stream to run, or an answer that needs no stream (a replay of an earlier call). */
    public sealed interface StreamOpening {

        record Replayed(InvocationResult result) implements StreamOpening {
        }

        record Open(OpenStream stream) implements StreamOpening {
        }
    }

    /**
     * Everything before the first byte is the same governed path as a plain call and is synchronous, so a refusal
     * (rate limit, key conflict, risk block, no model, budget) is an ordinary JSON error with its own status, not
     * an event on a stream that was never going to start. A stream is not retried and not failed over once the
     * provider has been asked: failover needs a clean "nothing happened", and a stream that has begun cannot say that.
     */
    public StreamOpening openStream(TenantContext tenant, String idempotencyKey, InvocationCommand command) {
        InvocationTracing.Invocation span = tracing.start(command.taskClass(), true);
        boolean opened = false;
        try (var scope = span.open()) {
            Prepared prepared = prepare(tenant, idempotencyKey, command, true, span);
            if (prepared instanceof Prepared.Finished finished) {
                return new StreamOpening.Replayed(finished.result());
            }
            Prepared.Ready ready = (Prepared.Ready) prepared;
            try {
                Route route = Route.of(ready.routed(), 1, false);
                Reservation reservation = admit(ready.call(), ready.routed(), ready.routed(), route, ready.unspent(),
                        ready.cacheTier());
                OpenStream stream = new OpenStream(ready, route, reservation);
                opened = true;
                return new StreamOpening.Open(stream);
            } catch (RuntimeException e) {
                ready.close();
                throw e;
            }
        } catch (RuntimeException e) {
            span.failed(e);
            throw e;
        } finally {
            // An admitted stream keeps its span open until it is run or abandoned, on whichever thread does that.
            if (!opened) {
                span.end();
            }
        }
    }

    /** Why a stream that did not finish cleanly ended, in words a client can act on. Never any output text. */
    public record StreamError(String code, String message) {
    }

    /** The terminal fact of a stream: the one ledger row's id, its status, and what to tell the client. */
    public record StreamOutcome(UUID ledgerId, UUID correlationId, InvocationStatus status, UsageReport usage,
                                com.explore.aigateway.core.stream.StreamEnd end, StreamError error,
                                DataSensitivity dataSensitivity, Integer firstTokenMs) {
    }

    /** One admitted stream: a reservation is held and a tenant permit is out. Run it, or abandon it, exactly once. */
    public final class OpenStream {

        private final Prepared.Ready ready;
        private final Route route;
        private final Reservation reservation;
        private boolean used;

        private OpenStream(Prepared.Ready ready, Route route, Reservation reservation) {
            this.ready = ready;
            this.route = route;
            this.reservation = reservation;
        }

        public UUID correlationId() {
            return ready.call().correlationId();
        }

        public String modelKey() {
            return ready.routed().model().modelKey();
        }

        /**
         * Streams to the sink, then writes the ledger row, settles the reservation and releases the permit, in
         * that order, and returns what happened. Blocks until the stream is over.
         */
        public StreamOutcome run(StreamSink sink) {
            claim();
            InvocationTracing.Invocation span = ready.call().span();
            try (var scope = span.open(); Prepared.Ready held = ready) {
                StreamRunner.Result result = new StreamRunner(guarded(held.routed()), held.request(),
                        g.streaming(), held.call().correlationId()).run(sink);
                StreamSettlement.Decision decision = StreamSettlement.decide(result.terminal(), result.chunks());
                UsageAttribution usage = UsageAttribution.forOutcome(held.routed(), decision.certainty(),
                        result.usage(), result.text(), estimator);
                UUID ledgerId = finish(held.call(), decision.status(), decision.certainty(),
                        route.withReason(decision.reason()), usage, null, reservation, result.providerMillis(),
                        reservation == null ? null : reservation.id(), result.firstTokenMillis());
                // Plan 13.1: timed once, from the terminal that wrote the row, after it committed.
                streamTimings.streamEnded(modelKey(), decision.status(), result.firstTokenMillis(),
                        result.providerMillis());
                if (result.firstTokenMillis() != null) {
                    span.firstToken(clock.millis() - result.providerMillis() + result.firstTokenMillis());
                }
                log.info("Invocation {} stream ended {} ({}) after {} chunk(s) on {}", held.call().correlationId(),
                        decision.status(), result.terminal().end(), result.chunks(), modelKey());
                return new StreamOutcome(ledgerId, held.call().correlationId(), decision.status(), usage.asReport(),
                        result.terminal().end(), error(result.terminal(), decision, held.call().correlationId()),
                        held.call().security().sensitivity, result.firstTokenMillis());
            } catch (RuntimeException e) {
                span.failed(e);
                throw e;
            } finally {
                span.end();
            }
        }

        /** The stream could not be started (nothing was sent): the row says so and the reservation is released. */
        public void abandon() {
            claim();
            try (Prepared.Ready held = ready) {
                finish(held.call(), InvocationStatus.NOT_SENT, ExecutionCertainty.NOT_EXECUTED,
                        route.withReason("stream not started"), held.unspent(), null, reservation, null);
            } finally {
                ready.call().span().end();
            }
        }

        private void claim() {
            if (used) {
                throw new IllegalStateException("a stream is run or abandoned exactly once");
            }
            used = true;
        }
    }

    private static StreamError error(com.explore.aigateway.core.stream.StreamLifecycle.Terminal terminal,
                                     StreamSettlement.Decision decision, UUID correlationId) {
        return switch (terminal.end()) {
            case COMPLETED, CLIENT_DISCONNECTED -> null;
            case OVERRUN -> new StreamError("STREAM_OVERRUN", "The stream was ended because it could not be delivered "
                    + "fast enough or exceeded its size cap. What had been generated is billed as usage.");
            case DEADLINE -> new StreamError("STREAM_DEADLINE", "The stream ran past its maximum duration and was "
                    + "ended. What had been generated is billed as usage.");
            case PROVIDER_FAILED -> decision.status() == InvocationStatus.PARTIAL_STREAM
                    ? new StreamError("STREAM_INTERRUPTED", "The provider's stream ended abnormally after output "
                    + "had begun. What had been generated is billed as usage.")
                    : new StreamError(failureResponse(terminal.failure(), correlationId, null).code(),
                    "The model could not serve this stream. See the status of the invocation.");
        };
    }

    private com.explore.aigateway.core.provider.ModelProvider guarded(RoutedModel model) {
        return tracing.traced(g.guards().guard(providers.get(model.model().provider()), model.model().modelKey()));
    }

    private static NormalizedCompletionRequest request(InvocationCommand command, RoutedModel routed, PromptRef prompt,
                                                       List<Message> messages, GenerationSettings settings) {
        return new NormalizedCompletionRequest(command.taskClass(), routed.model().modelKey(),
                routed.model().providerModelId(), prompt.id(), prompt.version(), prompt.hash(), messages, settings,
                command.tools());
    }

    private static boolean evaluation(InvocationCommand command) {
        return command.prompt() != null && command.prompt().evaluation();
    }

    /** Best effort, after the ledger commit: a cache write failure never fails a call that succeeded. */
    private void remember(Call call, NormalizedCompletionRequest request, RoutedModel used, String output,
                          String cacheKey, SemanticProbe probe) {
        if (output == null || evaluation(call.command())) {
            return;
        }
        CachedResponse response = new CachedResponse(output, used.model().modelKey(), clock.instant());
        String key = cacheKey != null ? cacheKey
                : CacheKeys.exact(CacheIdentity.of(call.tenant().tenantId(), request, policyVersion,
                        call.security().sensitivity));
        try {
            g.cache().put(call.tenant().tenantId(), key, response);
        } catch (RuntimeException e) {
            log.warn("Invocation {}: cache write skipped ({})", call.correlationId(), e.getClass().getSimpleName());
        }
        if (probe != null) {
            try {
                g.semanticCache().store(probe.entry(used.model().modelKey(),
                        g.semanticPolicy().thresholdFor(call.tenant().tenantId()), call.command(), response,
                        clock.instant().plus(g.semanticTtl())));
            } catch (RuntimeException e) {
                log.warn("Invocation {}: semantic cache write skipped ({})", call.correlationId(),
                        e.getClass().getSimpleName());
            }
        }
    }

    private InvocationResult cacheHit(Call call, Route route, UsageAttribution unspent, CachedResponse response,
                                      CacheTier tier, InvocationStatus status) {
        // No reservation, no provider tokens, no charge. The row says which tier answered, and under
        // which price list the zero was zero.
        UUID ledgerId = finish(call, status, ExecutionCertainty.NOT_EXECUTED,
                new Route(response.modelKey(), route.provider(), "cache " + tier.name().toLowerCase(), false),
                UsageAttribution.notChargedAt(unspent.pricingVersion(), unspent.region()), tier.name(), null, null);
        return new InvocationResult(ledgerId, call.correlationId(), status, response.output(), null, null, tier.name(),
                call.security().riskAction, call.security().sensitivity, null, FinishReason.STOP, List.of());
    }

    /** Refused at routing: no model is cleared for the level. No reservation exists yet and none is taken. */
    private GatewayException sensitivityBlocked(Call call, Route route, UsageAttribution usage, List<String> reasons) {
        UUID ledgerId = finish(call, InvocationStatus.SENSITIVITY_BLOCKED, ExecutionCertainty.NOT_EXECUTED, route,
                usage, null, null, null);
        // Model keys and the level only, never the text or what was detected.
        log.warn("Invocation {} refused: no model cleared for {} data ({})", call.correlationId(),
                call.security().sensitivity, reasons);
        return sensitivityBlockedResponse(call.correlationId(), ledgerId, call.security().sensitivity);
    }

    private static GatewayException sensitivityBlockedResponse(UUID correlationId, UUID ledgerId,
                                                              DataSensitivity level) {
        return new GatewayException(HttpStatus.UNPROCESSABLE_ENTITY, "SENSITIVITY_BLOCKED",
                "No available model is cleared for the sensitivity of this request. Nothing was sent to a model "
                        + "that is not cleared for it.", correlationId, ledgerId)
                .withDetails(level == null ? null : java.util.Map.of("dataSensitivity", level.name()));
    }

    private GatewayException riskBlocked(Call call, RequestScreen.Result screened) {
        UUID ledgerId = finish(call, InvocationStatus.RISK_BLOCKED, ExecutionCertainty.NOT_EXECUTED, Route.NONE,
                UsageAttribution.notCharged(), null, null, null);
        // The score and the id, never the text that produced it.
        log.warn("Invocation {} blocked by the risk policy (score {})", call.correlationId(), screened.riskScore());
        return new GatewayException(HttpStatus.UNPROCESSABLE_ENTITY, "RISK_BLOCKED",
                "This request was blocked by the tenant's risk policy. Nothing was sent to a model.",
                call.correlationId(), ledgerId);
    }

    private GatewayException budgetBlocked(Call call, Route route, UsageAttribution unspent, String cacheTier,
                                           Instant resetsAt) {
        UUID ledgerId = finish(call, InvocationStatus.BUDGET_BLOCKED, ExecutionCertainty.NOT_EXECUTED, route, unspent,
                cacheTier, null, null);
        long seconds = Math.max(1, Duration.between(clock.instant(), resetsAt).toSeconds());
        return new GatewayException(HttpStatus.TOO_MANY_REQUESTS, "BUDGET_BLOCKED",
                "This tenant's budget for the current window is used up. It resets at " + resetsAt + ".",
                call.correlationId(), ledgerId).retryAfter(seconds);
    }

    private GatewayException governanceUnavailable(Call call, Route route, UsageAttribution unspent, String cacheTier,
                                                   UUID reservationId, GovernanceUnavailableException cause) {
        UUID ledgerId = finish(call, InvocationStatus.GOVERNANCE_UNAVAILABLE, ExecutionCertainty.NOT_EXECUTED,
                route.withReason("governance unavailable: " + cause.getMessage()), unspent, cacheTier, null, null,
                reservationId);
        log.warn("Invocation {}: budget control unavailable, provider not called ({})", call.correlationId(),
                cause.getMessage());
        return new GatewayException(HttpStatus.SERVICE_UNAVAILABLE, "GOVERNANCE_UNAVAILABLE",
                "The budget control is unavailable, so the call was not made. Nothing was sent; retry later with "
                        + "the same Idempotency-Key.", call.correlationId(), ledgerId).retryAfter(5);
    }

    private ResolvedPrompt resolvePrompt(TenantContext tenant, InvocationCommand.PromptCall call) {
        // A pinned version is set only by the evaluation runner, to render the candidate under test.
        Optional<PromptVersion> found = call.pinnedVersion() == null
                ? promptStore.findActive(tenant.tenantId(), call.promptId())
                : promptStore.findVersion(tenant.tenantId(), call.promptId(), call.pinnedVersion());
        PromptVersion active = found
                .orElseThrow(() -> new GatewayException(HttpStatus.NOT_FOUND, "PROMPT_NOT_FOUND",
                        call.pinnedVersion() == null ? "No active version of this prompt."
                                : "That version of this prompt does not exist.", null, null));
        if (!active.contentIntact()) {
            log.error("Prompt {} v{} content does not match its stored checksum", active.promptId(), active.version());
            throw new GatewayException(HttpStatus.INTERNAL_SERVER_ERROR, "PROMPT_INTEGRITY_FAILURE",
                    "The active prompt version failed its integrity check.", null, null);
        }
        return active.resolve(call.variables());
    }

    private Optional<ClaimOutcome> claim(TenantContext tenant, String key, String fingerprint, Instant now) {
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
                                             ClaimOutcome outcome, UUID correlationId, Instant started,
                                             InvocationTracing.Invocation span) {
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
                    correlationId, started, span);
        };
    }

    private InvocationResult replay(TenantContext tenant, String key, InvocationCommand command,
                                    IdempotencyRecord original, UUID correlationId, Instant started,
                                    InvocationTracing.Invocation span) {
        Optional<LedgerEntry> originalRow = Optional.ofNullable(original.ledgerId())
                .flatMap(id -> ledgerStore.findById(tenant.tenantId(), id));
        UsageReport originalUsage = originalRow
                .filter(entry -> entry.inputTokens() != null && entry.outputTokens() != null)
                .map(entry -> new UsageReport(entry.inputTokens(), entry.outputTokens(),
                        entry.cachedInputTokens() == null ? 0 : entry.cachedInputTokens(), entry.usageSource()))
                .orElse(null);
        PromptRef originalPrompt = originalRow
                .map(e -> new PromptRef(e.promptId(), e.promptVersion(), e.resolvedPromptHash()))
                .orElse(PromptRef.NONE);
        Route originalRoute = originalRow.map(e -> new Route(e.modelKey(), e.provider(), null, false)).orElse(Route.NONE);

        UUID ledgerId = UUID.randomUUID();
        Call call = new Call(tenant, key, command, originalPrompt, correlationId, started, span);
        LedgerEntry row = entry(ledgerId, call, InvocationStatus.IDEMPOTENT_REPLAY, ExecutionCertainty.NOT_EXECUTED,
                originalRoute, UsageAttribution.notCharged(), null, null, null, null);
        tracing.step("gateway.ledger.write", () -> {
            transactions.executeWithoutResult(tx -> {
                ledgerStore.append(row);
                outboxStore.append(OutboxEvents.callRecorded(row));
            });
            return null;
        });
        span.row(row);
        // The original's finish reason, never its output or tool calls (neither was kept). OTHER when the original
        // row predates the column or cannot be read.
        FinishReason originalFinish = originalRow.map(LedgerEntry::finishReason).orElse(null);
        return new InvocationResult(ledgerId, correlationId, InvocationStatus.IDEMPOTENT_REPLAY, null,
                originalUsage, original.ledgerId(), null, null, null, null,
                originalFinish == null ? FinishReason.OTHER : originalFinish, List.of());
    }

    private UUID finish(Call call, InvocationStatus status, ExecutionCertainty certainty, Route route,
                        UsageAttribution usage, String cacheTier, Reservation reservation, Integer providerMs) {
        return finish(call, status, certainty, route, usage, cacheTier, reservation, providerMs,
                reservation == null ? null : reservation.id(), null);
    }

    private UUID finish(Call call, InvocationStatus status, ExecutionCertainty certainty, Route route,
                        UsageAttribution usage, String cacheTier, Reservation reservation, Integer providerMs,
                        UUID reservationIdOnRow) {
        return finish(call, status, certainty, route, usage, cacheTier, reservation, providerMs, reservationIdOnRow,
                null);
    }

    /**
     * The ledger row, its outbox event, the reservation's fate and the key's terminal state, in one
     * transaction. The reservation follows execution certainty: executed is settled at the attributed
     * cost, not executed is released, unknown is held (ADR-12). The projection follows after commit.
     */
    private UUID finish(Call call, InvocationStatus status, ExecutionCertainty certainty, Route route,
                        UsageAttribution usage, String cacheTier, Reservation reservation, Integer providerMs,
                        UUID reservationIdOnRow, Integer firstTokenMs) {
        UUID ledgerId = UUID.randomUUID();
        LedgerEntry row = entry(ledgerId, call, status, certainty, route, usage, cacheTier, providerMs,
                reservationIdOnRow, firstTokenMs);
        Instant now = clock.instant();
        AtomicReference<BudgetUsage> after = new AtomicReference<>();
        tracing.step("gateway.ledger.write", () -> writeRow(call, row, certainty, usage, reservation, ledgerId, now,
                status, after));
        call.span().row(row);
        if (after.get() != null && !g.budget().projectQuietly(call.tenant().tenantId(), reservation.windowStart(),
                after.get())) {
            log.warn("Invocation {}: budget projection after settlement missed; the reconciler will repair it",
                    call.correlationId());
        }
        return ledgerId;
    }

    /** The one transaction of {@link #finish}: ledger row, outbox event, audit, reservation and key state. */
    private Void writeRow(Call call, LedgerEntry row, ExecutionCertainty certainty, UsageAttribution usage,
                          Reservation reservation, UUID ledgerId, Instant now, InvocationStatus status,
                          AtomicReference<BudgetUsage> after) {
        transactions.executeWithoutResult(tx -> {
            ledgerStore.append(row);
            outboxStore.append(OutboxEvents.callRecorded(row));
            // Same transaction as the ledger row: a detection event cannot exist without its call, or the reverse.
            call.security().audit.forEach(g.securityAudit()::append);
            // D1.2.4: a flagged, blocked or RESTRICTED call is queued for a person, in the same transaction.
            enqueueForReview(call, ledgerId, now);
            // D1.3.1: the run's token count moves with the row that charged it, in the same transaction.
            if (call.tools().runId != null && certainty != ExecutionCertainty.NOT_EXECUTED) {
                tools.runs().addTokens(call.tenant().tenantId(), call.tools().runId, tokens(usage), now);
            }
            if (reservation != null) {
                switch (certainty) {
                    case EXECUTED -> after.set(g.budgetStore().settle(reservation.id(), tokens(usage),
                            usage.actualCostUsd() == null ? reservation.estimatedCostUsd() : usage.actualCostUsd(),
                            ledgerId, now));
                    case NOT_EXECUTED -> after.set(g.budgetStore().release(reservation.id(), ReservationState.RELEASED,
                            now));
                    case UNKNOWN -> g.budgetStore().holdUnknown(reservation.id(), ledgerId);
                }
            }
            switch (idempotencyPolicy.actionFor(status, certainty)) {
                case COMPLETE -> idempotencyStore.markCompleted(call.tenant().tenantId(), call.key(), ledgerId, now);
                case MARK_UNKNOWN -> idempotencyStore.markUnknown(call.tenant().tenantId(), call.key(), ledgerId, now);
                case RELEASE -> idempotencyStore.release(call.tenant().tenantId(), call.key());
            }
        });
        return null;
    }

    /**
     * Queues the call for human review when {@link ReviewPolicy} says so. Ids, reasons, score, level and detector
     * counts only: the item has no field for prompt or response text.
     */
    private void enqueueForReview(Call call, UUID ledgerId, Instant now) {
        SecurityState s = call.security();
        String level = s.sensitivity == null ? null : s.sensitivity.name();
        List<ReviewReason> reasons = ReviewPolicy.reasons(s.screenAction, level);
        if (reasons.isEmpty()) {
            return;
        }
        java.util.Map<String, Integer> counts = new java.util.TreeMap<>();
        s.audit.forEach(a -> counts.merge(a.detectorType(), a.matchCount(), Integer::sum));
        reviewQueue.append(ReviewItem.pending(ledgerId, call.tenant().tenantId(), call.tenant().subject(),
                call.correlationId(), call.prompt().id(), call.prompt().version(), call.prompt().hash(), reasons,
                s.riskScore, s.screenAction, level, counts, now));
    }

    /** Optional so unit-test wiring needs no database: without it no client may offer a tool (D1.3.1). */
    @Autowired(required = false)
    void toolGovernance(ToolGovernance governance) {
        this.tools = governance == null ? ToolGovernance.denyAll() : governance;
    }

    /**
     * D1.3.1: counts one step of the caller's agent run, or refuses with 429 AGENT_RUN_LIMIT. Before the claim and
     * writes no ledger row, like the rate limit: a runaway loop must not become a runaway table. True when a step was
     * counted, so a conflict that turns out not to be a new step can give it back. A refused step whose key is already
     * known goes on to the claim instead: a retry of a step that was admitted is a replay (or a conflict), not a new
     * step, and must get the same answer after the run reached its limit as before.
     */
    private boolean admitAgentStep(TenantContext tenant, String idempotencyKey, InvocationCommand command,
                                   UUID correlationId, Instant now) {
        if (command.agentRunId() == null) {
            return false;
        }
        AgentRunStore.Admission admission = tools.runs().admitStep(tenant.tenantId(), command.agentRunId(),
                tools.limits(), now);
        if (admission instanceof AgentRunStore.Admission.Refused refused) {
            if (idempotencyStore.find(tenant.tenantId(), idempotencyKey).isPresent()) {
                return false;
            }
            // Which limit and the counts. Not the run id: it is the caller's identifier, kept to the ledger.
            log.warn("Invocation {} refused: agent run {} limit reached ({} steps, {} tokens)", correlationId,
                    refused.limit(), refused.usage().steps(), refused.usage().tokens());
            boolean steps = "STEPS".equals(refused.limit());
            throw new GatewayException(HttpStatus.TOO_MANY_REQUESTS, "AGENT_RUN_LIMIT",
                    (steps ? "This agent run has used its " + tools.limits().maxSteps() + " steps."
                            : "This agent run has used its token budget of " + tools.limits().maxTokens() + ".")
                            + " Nothing was processed; start a new run.", correlationId, null)
                    .withDetails(java.util.Map.of("limit", refused.limit(), "steps", refused.usage().steps(),
                            "tokens", refused.usage().tokens()));
        }
        return true;
    }

    private void returnAgentStep(TenantContext tenant, InvocationCommand command, boolean counted) {
        if (counted) {
            tools.runs().returnStep(tenant.tenantId(), command.agentRunId(), clock.instant());
        }
    }

    /** Tool calls naming a tool the request did not offer (or any tool call when none was offered). */
    private static List<ToolCall> unofferedCalls(InvocationCommand command, CompletionResult result) {
        java.util.Set<String> offered = java.util.Set.copyOf(command.toolNames());
        return result.toolCalls().stream().filter(c -> !offered.contains(c.name())).toList();
    }

    /** Optional so unit-test wiring needs no database; the application context always provides one. */
    @Autowired(required = false)
    void reviewQueue(ReviewQueueStore store) {
        this.reviewQueue = store == null ? ReviewQueueStore.NONE : store;
    }

    private static long tokens(UsageAttribution usage) {
        return (usage.inputTokens() == null ? 0 : usage.inputTokens())
                + (long) (usage.outputTokens() == null ? 0 : usage.outputTokens());
    }

    private LedgerEntry entry(UUID ledgerId, Call call, InvocationStatus status, ExecutionCertainty certainty,
                              Route route, UsageAttribution usage, String cacheTier, Integer providerMs,
                              UUID reservationId, Integer firstTokenMs) {
        return new LedgerEntry(ledgerId, call.tenant().tenantId(), call.tenant().subject(), call.correlationId(),
                call.key(), call.command().taskClass(), status,
                route.modelKey(), route.provider(), route.reason(), route.fallback(),
                call.prompt().id(), call.prompt().version(), call.prompt().hash(), policyVersion,
                usage.inputTokens(), usage.outputTokens(), usage.cachedInputTokens(), usage.source(),
                usage.estimatedCostUsd(), usage.actualCostUsd(), usage.pricingVersion(), usage.region(),
                millisSince(call.started()), providerMs, cacheTier, certainty, reservationId, RetentionClass.STANDARD,
                clock.instant(), firstTokenMs, call.security().sensitivity, call.tools().activity,
                call.tools().finishReason);
    }

    private static GatewayException failureResponse(FailureClassification c, UUID correlationId, UUID ledgerId) {
        return switch (c.status()) {
            case NOT_SENT, RETRYABLE_FAILURE -> {
                boolean overload = ModelGuards.OVERLOADED.equals(c.reason());
                boolean open = ModelGuards.CIRCUIT_OPEN.equals(c.reason());
                String code = overload ? ModelGuards.OVERLOADED : open ? "MODEL_UNAVAILABLE" : c.status().name();
                yield new GatewayException(HttpStatus.SERVICE_UNAVAILABLE, code,
                        (overload ? "The gateway is at capacity for this model. "
                                : open ? "The model is temporarily unavailable. "
                                : "The model provider could not be reached. ")
                                + "Nothing was processed; it is safe to retry with the same Idempotency-Key.",
                        correlationId, ledgerId).retryAfter(overload ? 1 : 5);
            }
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

    /** The embedded final user message and its context digest, computed once and reused for the write. */
    private record SemanticProbe(String text, float[] vector, String context, String embeddingModel, String tenantId) {

        static SemanticProbe of(Governance g, TenantContext tenant, NormalizedCompletionRequest request,
                                String policyVersion, DataSensitivity level) {
            List<Message> messages = request.messages();
            Message last = messages.get(messages.size() - 1);
            if (last.role() != MessageRole.USER) {
                throw new IllegalStateException("semantic cache needs a final user message");
            }
            String context = CacheKeys.digest(CacheIdentity.semanticContext(tenant.tenantId(), request, policyVersion,
                    level));
            return new SemanticProbe(last.content(), g.embeddings().embed(last.content()), context,
                    g.embeddings().model(), tenant.tenantId());
        }

        SemanticCache.Query query(String modelKey, java.math.BigDecimal threshold, InvocationCommand command) {
            return new SemanticCache.Query(tenantId, command.taskClass(), modelKey, context, embeddingModel, vector,
                    threshold);
        }

        SemanticCache.Entry entry(String modelKey, java.math.BigDecimal threshold, InvocationCommand command,
                                  CachedResponse response, Instant expiresAt) {
            return new SemanticCache.Entry(tenantId, command.taskClass(), modelKey, context, embeddingModel, threshold,
                    text, response, vector, expiresAt);
        }

        @Override
        public String toString() {
            return "SemanticProbe[text=<redacted>]";
        }
    }

    /** Which model the row is about, and why. All null when no model was involved. */
    private record Route(String modelKey, String provider, String reason, boolean fallback) {

        static final Route NONE = new Route(null, null, null, false);

        static Route of(RoutedModel routed, int attempts, boolean fallback) {
            String reason = attempts > 1 ? routed.reason() + "; attempts=" + attempts : routed.reason();
            return new Route(routed.model().modelKey(), routed.model().provider().name(), bounded(reason), fallback);
        }

        static Route unrouted(NoEligibleModelException e) {
            return new Route(null, null, bounded("no eligible model: " + String.join("; ", e.reasons())), false);
        }

        Route withReason(String why) {
            return new Route(modelKey, provider, bounded(why), fallback);
        }

        private static String bounded(String reason) {
            return reason.length() <= 256 ? reason : reason.substring(0, 256);
        }
    }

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

package com.explore.aigateway.api.invocation;

import com.explore.aigateway.adapters.provider.stub.StubModelProvider;
import com.explore.aigateway.api.error.GatewayException;
import com.explore.aigateway.core.catalogue.ModelCatalogue;
import com.explore.aigateway.core.catalogue.ModelDescriptor;
import com.explore.aigateway.core.catalogue.ModelLifecycle;
import com.explore.aigateway.core.cost.CostEngine;
import com.explore.aigateway.core.idempotency.IdempotencyPolicy;
import com.explore.aigateway.core.idempotency.IdempotencyRecord;
import com.explore.aigateway.core.idempotency.IdempotencyState;
import com.explore.aigateway.core.idempotency.IdempotencyStore;
import com.explore.aigateway.core.invocation.CompletionResult;
import com.explore.aigateway.core.invocation.ExecutionCertainty;
import com.explore.aigateway.core.invocation.InvocationStatus;
import com.explore.aigateway.core.invocation.Message;
import com.explore.aigateway.core.invocation.MessageRole;
import com.explore.aigateway.core.invocation.NormalizedCompletionRequest;
import com.explore.aigateway.core.invocation.TaskClass;
import com.explore.aigateway.core.invocation.UsageSource;
import com.explore.aigateway.core.ledger.LedgerEntry;
import com.explore.aigateway.core.ledger.LedgerStore;
import com.explore.aigateway.core.outbox.OutboxEvent;
import com.explore.aigateway.core.outbox.OutboxStore;
import com.explore.aigateway.core.pricing.PriceEntry;
import com.explore.aigateway.core.prompt.PromptDefinition;
import com.explore.aigateway.core.prompt.PromptRuleViolation;
import com.explore.aigateway.core.prompt.PromptStatus;
import com.explore.aigateway.core.prompt.PromptStore;
import com.explore.aigateway.core.prompt.PromptVersion;
import com.explore.aigateway.core.prompt.VariableSchema;
import com.explore.aigateway.core.prompt.VariableSpec;
import com.explore.aigateway.core.provider.Capability;
import com.explore.aigateway.core.provider.ProviderExecutor;
import com.explore.aigateway.core.provider.ProviderId;
import com.explore.aigateway.core.routing.ModelRouter;
import com.explore.aigateway.core.tenant.TenantContext;
import com.explore.aigateway.core.tokens.TokenEstimator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.transaction.support.TransactionOperations;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * RELEASE-BLOCKING (plan 1.7). Every terminal status writes exactly one ledger row.
 * <p>
 * Three checks, each closing a different gap:
 * <ol>
 *   <li>Every {@link InvocationStatus} has a row in {@code docs/FLOWS.md} section 10. A status added in
 *       code without documentation fails here.</li>
 *   <li>Every status is either reachable now (and exercised below) or listed in {@link #DEFERRED} with
 *       the phase that makes it reachable. A new status that is neither fails here, so nobody can add
 *       one and forget the ledger path.</li>
 *   <li>Every reachable status, driven through the real {@link InvocationService}, appends exactly one
 *       row with that status.</li>
 * </ol>
 * Uses in-memory stores because this is a unit test of the orchestration's ledger discipline; the
 * same paths run against real Postgres in the *IT classes.
 */
@DisplayName("Ledger completeness (plan 1.7, release-blocking)")
class LedgerCompletenessTest {

    /** Statuses that exist in the model but cannot occur until a later phase builds their path. */
    private static final Map<InvocationStatus, Integer> DEFERRED = new EnumMap<>(Map.of(
            InvocationStatus.FALLBACK_OK, 4,
            InvocationStatus.CACHE_HIT_EXACT, 4,
            InvocationStatus.CACHE_HIT_SEMANTIC, 4,
            InvocationStatus.BUDGET_BLOCKED, 4,
            InvocationStatus.GOVERNANCE_UNAVAILABLE, 4,
            InvocationStatus.CACHE_DEGRADED, 4,
            InvocationStatus.RISK_BLOCKED, 5,
            InvocationStatus.PARTIAL_STREAM, 7));

    private static final Set<InvocationStatus> REACHABLE = EnumSet.of(
            InvocationStatus.OK,
            InvocationStatus.IDEMPOTENT_REPLAY,
            InvocationStatus.NOT_SENT,
            InvocationStatus.RETRYABLE_FAILURE,
            InvocationStatus.PROVIDER_CONTRACT_FAILURE,
            InvocationStatus.UNKNOWN_OUTCOME);

    private static final TenantContext TENANT = new TenantContext("tenant-ledger", "user-1", Set.of());

    @Test
    @DisplayName("every status in code has a row in FLOWS.md section 10")
    void everyStatusIsDocumented() throws IOException {
        Set<String> documented = documentedStatuses();
        for (InvocationStatus status : InvocationStatus.values()) {
            assertTrue(documented.contains(status.name()),
                    status + " has no row in docs/FLOWS.md section 10. Add the row, then the test case.");
        }
    }

    @Test
    @DisplayName("every status is either reachable and tested, or deferred to a named phase")
    void everyStatusIsAccountedFor() {
        for (InvocationStatus status : InvocationStatus.values()) {
            boolean reachable = REACHABLE.contains(status);
            boolean deferred = DEFERRED.containsKey(status);
            if (reachable == deferred) {
                fail(status + " must be in exactly one of REACHABLE or DEFERRED");
            }
        }
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = InvocationStatus.class,
            names = {"OK", "NOT_SENT", "RETRYABLE_FAILURE", "PROVIDER_CONTRACT_FAILURE", "UNKNOWN_OUTCOME"})
    @DisplayName("each reachable status writes exactly one row")
    void reachableStatusWritesOneRow(InvocationStatus status) {
        Fixture f = new Fixture();
        String content = switch (status) {
            case OK -> "plain request";
            case NOT_SENT -> "[[stub:fail=NOT_SENT]] x";
            case RETRYABLE_FAILURE -> "[[stub:fail=RETRYABLE]] x";
            case PROVIDER_CONTRACT_FAILURE -> "[[stub:fail=CONTRACT]] x";
            case UNKNOWN_OUTCOME -> "[[stub:fail=UNKNOWN]] x";
            default -> throw new IllegalArgumentException(status.name());
        };

        try {
            f.service.invoke(TENANT, "key-" + status, command(content));
        } catch (GatewayException expectedForFailures) {
            // Failures surface as typed errors; the ledger row is what this test is about.
        }

        assertEquals(1, f.ledger.rows.size(), "exactly one ledger row for " + status);
        assertEquals(status, f.ledger.rows.get(0).status());
        assertEquals(1, f.outbox.events.size(), "exactly one outbox event per ledger row (plan 2.6)");
        assertEquals(f.ledger.rows.get(0).id(), f.outbox.events.get(0).aggregateId());
    }

    @Test
    @DisplayName("a prompt-backed call carries prompt id, version and resolved checksum on its row (plan 2.7)")
    void promptIdentityIsOnTheLedger() {
        Fixture f = new Fixture();
        PromptVersion v3 = f.prompts.activate("recon.summary", 3, "Summarise {{account}}.");

        f.service.invoke(TENANT, "key-prompt", InvocationCommand.forPrompt(TaskClass.SUMMARY, "recon.summary",
                Map.of("account", "ACC-7")));

        LedgerEntry row = f.ledger.rows.get(0);
        assertEquals("recon.summary", row.promptId());
        assertEquals(3, row.promptVersion());
        assertEquals(v3.resolve(Map.of("account", "ACC-7")).resolvedChecksum(), row.resolvedPromptHash());
        assertEquals("recon.summary", f.outbox.events.get(0).payload().get("promptId"));
    }

    @Test
    @DisplayName("a replay names the version the original call used, even after a promotion")
    void replayKeepsTheOriginalPromptVersion() {
        Fixture f = new Fixture();
        f.prompts.activate("recon.summary", 1, "Summarise {{account}}.");
        InvocationCommand call = InvocationCommand.forPrompt(TaskClass.SUMMARY, "recon.summary",
                Map.of("account", "ACC-7"));
        f.service.invoke(TENANT, "key-prompt-replay", call);

        f.prompts.activate("recon.summary", 2, "Briefly summarise {{account}}.");
        f.service.invoke(TENANT, "key-prompt-replay", call);

        assertEquals(InvocationStatus.IDEMPOTENT_REPLAY, f.ledger.rows.get(1).status());
        assertEquals(1, f.ledger.rows.get(1).promptVersion());
        assertEquals(f.ledger.rows.get(0).resolvedPromptHash(), f.ledger.rows.get(1).resolvedPromptHash());
    }

    @Test
    @DisplayName("an unknown prompt or a bad variable is a client error: no key claimed, no row written")
    void promptErrorsWriteNoRow() {
        Fixture f = new Fixture();
        f.prompts.activate("recon.summary", 1, "Summarise {{account}}.");

        GatewayException missing = assertThrows(GatewayException.class,
                () -> f.service.invoke(TENANT, "key-missing", InvocationCommand.forPrompt(TaskClass.SUMMARY,
                        "no.such.prompt", Map.of())));
        assertEquals(404, missing.status().value());
        assertThrows(PromptRuleViolation.class,
                () -> f.service.invoke(TENANT, "key-bad-var", InvocationCommand.forPrompt(TaskClass.SUMMARY,
                        "recon.summary", Map.of("account", "A", "extra", "x"))));

        assertEquals(0, f.ledger.rows.size());
        assertTrue(f.idempotency.records.isEmpty());
    }

    @Test
    @DisplayName("an OK row carries the chosen model, reported usage, a priced cost and its price list (plan 3.4)")
    void okRowCarriesCostProvenance() {
        Fixture f = new Fixture();
        f.service.invoke(TENANT, "key-cost", command("price this call"));

        LedgerEntry row = f.ledger.rows.get(0);
        assertEquals("stub-echo", row.modelKey());
        assertEquals("STUB", row.provider());
        assertEquals(UsageSource.PROVIDER_REPORTED, row.usageSource());
        assertEquals("test-prices", row.pricingVersion());
        assertEquals("local", row.region());
        assertEquals(0, CostEngine.price(row.inputTokens(), 0, row.outputTokens(), Fixture.PRICE).amountUsd()
                .compareTo(row.actualCostUsd()));
        assertTrue(row.estimatedCostUsd().compareTo(row.actualCostUsd()) >= 0, "the estimate is a ceiling");
    }

    @Test
    @DisplayName("an unknown outcome: one attempt, actual cost null, estimate kept, key held (plan 3.6)")
    void unknownOutcomeIsAttemptedOnceAndLeftUnpriced() {
        Fixture f = new Fixture();
        assertThrows(GatewayException.class,
                () -> f.service.invoke(TENANT, "key-unknown", command("[[stub:fail=UNKNOWN]] x")));

        LedgerEntry row = f.ledger.rows.get(0);
        assertEquals(1, f.provider.calls, "never re-sent, although two attempts are allowed");
        assertEquals(null, row.actualCostUsd());
        assertTrue(row.estimatedCostUsd().signum() > 0);
        assertEquals(ExecutionCertainty.UNKNOWN, row.executionCertainty());
        assertEquals(IdempotencyState.UNKNOWN_OUTCOME, f.idempotency.records.values().iterator().next().state());
    }

    @Test
    @DisplayName("a not-sent failure is retried within the limit, still writes one row, and costs zero")
    void notSentIsRetriedAndFree() {
        Fixture f = new Fixture();
        assertThrows(GatewayException.class,
                () -> f.service.invoke(TENANT, "key-ns", command("[[stub:fail=NOT_SENT]] x")));

        assertEquals(2, f.provider.calls);
        assertEquals(1, f.ledger.rows.size());
        assertEquals(0, f.ledger.rows.get(0).actualCostUsd().signum());
        assertTrue(f.ledger.rows.get(0).routingReason().contains("attempts=2"));
        assertTrue(f.idempotency.records.isEmpty(), "released: the client may retry");
    }

    @Test
    @DisplayName("no eligible model is a PROVIDER_CONTRACT_FAILURE row with no model and no charge")
    void noEligibleModelWritesOneRow() {
        Fixture f = new Fixture(List.of("not-in-catalogue"));
        GatewayException e = assertThrows(GatewayException.class,
                () -> f.service.invoke(TENANT, "key-none", command("hello")));

        assertEquals(503, e.status().value());
        LedgerEntry row = f.ledger.rows.get(0);
        assertEquals(InvocationStatus.PROVIDER_CONTRACT_FAILURE, row.status());
        assertEquals(null, row.modelKey());
        assertEquals(0, row.actualCostUsd().signum());
        assertEquals(0, f.provider.calls);
        assertTrue(f.idempotency.records.isEmpty(), "nothing ran, so the key is released");
    }

    @Test
    @DisplayName("IDEMPOTENT_REPLAY writes one row of its own and does not execute again")
    void replayWritesOneRow() {
        Fixture f = new Fixture();
        f.service.invoke(TENANT, "key-replay", command("same"));
        f.service.invoke(TENANT, "key-replay", command("same"));

        assertEquals(2, f.ledger.rows.size());
        assertEquals(InvocationStatus.OK, f.ledger.rows.get(0).status());
        assertEquals(InvocationStatus.IDEMPOTENT_REPLAY, f.ledger.rows.get(1).status());
        assertEquals(2, f.outbox.events.size(), "the replay row gets its own event too");
    }

    @Test
    @DisplayName("a 409 or 422 is not an invocation and writes no row")
    void conflictsWriteNoRow() {
        Fixture f = new Fixture();
        f.service.invoke(TENANT, "key-conflict", command("one"));
        int before = f.ledger.rows.size();
        try {
            f.service.invoke(TENANT, "key-conflict", command("two"));
            fail("expected 422");
        } catch (GatewayException e) {
            assertEquals(422, e.status().value());
        }
        assertEquals(before, f.ledger.rows.size());
    }

    private static InvocationCommand command(String content) {
        return new InvocationCommand(TaskClass.SUMMARY, List.of(new Message(MessageRole.USER, content)), null);
    }

    private static Set<String> documentedStatuses() throws IOException {
        Path flows = locate("docs/FLOWS.md");
        String text = Files.readString(flows);
        int start = text.indexOf("## 10. Status reference");
        assertTrue(start >= 0, "FLOWS.md has no section 10 'Status reference'");
        Set<String> names = new HashSet<>();
        Pattern token = Pattern.compile("`([A-Z_]+)`");
        for (String line : text.substring(start).split("\n")) {
            if (!line.startsWith("| `")) {
                continue;
            }
            String firstCell = line.split("\\|")[1];
            Matcher m = token.matcher(firstCell);
            String previous = null;
            while (m.find()) {
                String name = m.group(1);
                // "`CACHE_HIT_EXACT` / `_SEMANTIC`" documents CACHE_HIT_SEMANTIC by suffix.
                if (name.startsWith("_") && previous != null) {
                    name = previous.substring(0, previous.lastIndexOf('_')) + name;
                }
                names.add(name);
                previous = name;
            }
        }
        return names;
    }

    private static Path locate(String relative) {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null) {
            Path candidate = dir.resolve(relative);
            if (Files.exists(candidate)) {
                return candidate;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException(relative + " not found from " + Path.of("").toAbsolutePath());
    }

    /** Real service, real stub, real router and executor, in-memory stores. */
    private static final class Fixture {
        static final PriceEntry PRICE = new PriceEntry(UUID.randomUUID(), "stub-echo", "test-prices", "local",
                new BigDecimal("0.00100000"), new BigDecimal("0.00200000"), null, Instant.EPOCH);

        final MemoryLedger ledger = new MemoryLedger();
        final MemoryIdempotency idempotency = new MemoryIdempotency();
        final MemoryOutbox outbox = new MemoryOutbox();
        final ActivePrompts prompts = new ActivePrompts();
        final CountingStub provider = new CountingStub();
        final InvocationService service;

        Fixture() {
            this(List.of("stub-echo"));
        }

        Fixture(List<String> preference) {
            TokenEstimator estimator = new TokenEstimator();
            ModelRouter router = new ModelRouter(new OneModelCatalogue(), preference, Set.of(ProviderId.STUB),
                    estimator);
            service = new InvocationService(idempotency, new IdempotencyPolicy(Duration.ofHours(1)), ledger, outbox,
                    prompts, router, new ProviderRegistry(List.of(provider)),
                    new ProviderExecutor(new ProviderExecutor.RetryPolicy(2, Duration.ZERO), d -> { }),
                    estimator, TransactionOperations.withoutTransaction(), Clock.systemUTC(), "p1");
        }
    }

    private static final class CountingStub extends StubModelProvider {
        int calls;

        @Override
        public CompletionResult complete(NormalizedCompletionRequest request) {
            calls++;
            return super.complete(request);
        }
    }

    private static final class OneModelCatalogue implements ModelCatalogue {
        private static final ModelDescriptor STUB = new ModelDescriptor("stub-echo", ProviderId.STUB, "stub-echo",
                Set.of(Capability.CHAT), 128000, 4096, "local", ModelLifecycle.ACTIVE, false, "o200k_base");

        @Override
        public Optional<ModelDescriptor> findModel(String modelKey) {
            return STUB.modelKey().equals(modelKey) ? Optional.of(STUB) : Optional.empty();
        }

        @Override
        public Optional<PriceEntry> priceInForce(String modelKey, String region, Instant at) {
            return STUB.modelKey().equals(modelKey) ? Optional.of(Fixture.PRICE) : Optional.empty();
        }
    }

    private static final class MemoryOutbox implements OutboxStore {
        final List<OutboxEvent> events = new ArrayList<>();

        @Override
        public void append(OutboxEvent event) {
            events.add(event);
        }
    }

    /** Only what the invocation path reads: the active version per prompt id, for one tenant. */
    private static final class ActivePrompts implements PromptStore {
        final Map<String, PromptVersion> active = new HashMap<>();

        PromptVersion activate(String promptId, int version, String template) {
            PromptDefinition d = new PromptDefinition(promptId, "", template,
                    new VariableSchema(List.of(VariableSpec.string("account", true, 40))), null);
            PromptVersion v = new PromptVersion(UUID.randomUUID(), TENANT.tenantId(), version, d.checksum(), d,
                    PromptStatus.ACTIVE, "author", Instant.EPOCH, Instant.EPOCH);
            active.put(promptId, v);
            return v;
        }

        @Override
        public Optional<PromptVersion> findActive(String tenantId, String promptId) {
            return Optional.ofNullable(active.get(promptId)).filter(v -> v.tenantId().equals(tenantId));
        }

        @Override
        public PromptVersion insertNextVersion(String t, PromptDefinition d, String by, Instant at) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<PromptVersion> findVersion(String t, String p, int v) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<PromptVersion> listVersions(String t, String p) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<PromptSummary> listPrompts(String t) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<PromptVersion> lockVersions(String t, String p) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void changeStatus(String t, UUID id, PromptStatus s, Instant at) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class MemoryLedger implements LedgerStore {
        final List<LedgerEntry> rows = new ArrayList<>();

        @Override
        public void append(LedgerEntry entry) {
            rows.add(entry);
        }

        @Override
        public Optional<LedgerEntry> findById(String tenantId, UUID id) {
            return rows.stream().filter(r -> r.tenantId().equals(tenantId) && r.id().equals(id)).findFirst();
        }

        @Override
        public Optional<LedgerEntry> findByCorrelationId(String tenantId, UUID correlationId) {
            return rows.stream().filter(r -> r.tenantId().equals(tenantId) && r.correlationId().equals(correlationId))
                    .findFirst();
        }
    }

    private static final class MemoryIdempotency implements IdempotencyStore {
        final Map<String, IdempotencyRecord> records = new HashMap<>();

        private static String k(String tenant, String key) {
            return tenant + "\u0000" + key;
        }

        @Override
        public boolean tryInsert(String tenantId, String key, String fingerprint, Instant claimedAt, Instant expiresAt) {
            return records.putIfAbsent(k(tenantId, key), new IdempotencyRecord(tenantId, key, fingerprint,
                    IdempotencyState.IN_PROGRESS, null, claimedAt, expiresAt)) == null;
        }

        @Override
        public Optional<IdempotencyRecord> find(String tenantId, String key) {
            return Optional.ofNullable(records.get(k(tenantId, key)));
        }

        @Override
        public void markCompleted(String tenantId, String key, UUID ledgerId, Instant at) {
            transition(tenantId, key, IdempotencyState.COMPLETED, ledgerId);
        }

        @Override
        public void markUnknown(String tenantId, String key, UUID ledgerId, Instant at) {
            transition(tenantId, key, IdempotencyState.UNKNOWN_OUTCOME, ledgerId);
        }

        @Override
        public void release(String tenantId, String key) {
            records.remove(k(tenantId, key));
        }

        private void transition(String tenantId, String key, IdempotencyState state, UUID ledgerId) {
            IdempotencyRecord r = records.get(k(tenantId, key));
            records.put(k(tenantId, key), new IdempotencyRecord(r.tenantId(), r.idempotencyKey(),
                    r.requestFingerprint(), state, ledgerId, r.claimedAt(), r.expiresAt()));
        }
    }
}

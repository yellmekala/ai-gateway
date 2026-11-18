# ai-gateway: feature testing guide

Scope: every built feature, the automated tests that hold it, how to run them, what a good run prints, how they fail,
and what to say about them in an interview. This is the test-centred guide. For hand-run `curl` walkthroughs with
captured responses, see [`docs/FEATURE_TESTING_GUIDE.md`](../FEATURE_TESTING_GUIDE.md) (the manual walkthrough).

Last full run: **2026-11-18**, `./mvnw -B -ntp verify`, BUILD SUCCESS, on one Windows laptop, stub provider, no key, no spend.

| Module | Unit (surefire) | Integration (failsafe) |
|---|---|---|
| gateway-core | 320 | none |
| gateway-adapters | 29 | 133 (3 skipped: need a key) |
| gateway-api | 89 | 221 |
| gateway-eval | 17 (1 skipped: live) | none |
| usage-aggregator | 16 | 16 |
| gateway-console (Vitest) | 12 | Playwright golden path: 4 specs |

Totals: 471 unit and 370 integration run, 4 skipped, 0 failed. The `verify_guide.sh` re-run on the same day: 64 passed,
0 failed (`docs/evidence/phase14/verify-guide-rerun-2026-11-18.txt`).

## Run types

- **Default build** (free, CI job `verify`): `./mvnw -B -ntp verify`. Unit tests with surefire; `*IT` with failsafe on
  Testcontainers (Postgres with pgvector, Redis, Kafka, an S3 mock). Needs Docker, no key.
- **Opt-in, paid**: tests tagged `openai` or `bedrock` skip themselves without a key. Never in CI. Ask before running.
- **Local stack**: `scripts/dev-token.sh` plus a running jar, for `verify_guide.sh` and the Playwright run.
- **Console**: `cd gateway-console && npm ci && npm run typecheck && npm test && npm run build` (CI job `console`).
- **Golden path in CI**: CI job `e2e` starts Postgres, two Redis instances and the jar on the stub provider, then runs
  `npm run e2e` (4 serial Playwright specs). No key.

Run one integration class: `./mvnw -B -ntp -pl gateway-api -am verify -Dit.test=<Class> -Dtest=NoSuchTest
-Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false`. Run one unit class: `-Dtest=<Class>`
with the same `failIfNoSpecifiedTests` flag.

## Index

| ID | Feature | Main tests |
|---|---|---|
| [T1](#t1-one-call-one-ledger-row-idempotency) | Governed call, ledger, idempotency | `LedgerCompletenessTest`, `IdempotencyRaceIT`, `ChatEndpointIT` |
| [T2](#t2-identity-and-tenant-isolation) | Identity, token lifetime, tenant isolation | `ChatEndpointIT`, `ServiceTokenIT`, `TenantIsolationIT` |
| [T3](#t3-unknown-outcome-never-retried) | Unknown outcome | `UnknownOutcomeIT` |
| [T4](#t4-budget-reservation) | Budget reservation | `BudgetReservationConcurrencyIT`, `BudgetStoreIT` |
| [T5](#t5-caches) | Exact and semantic caches | `CacheControlsIT`, `SemanticCacheIT`, `CacheFailOpenIT`, `CacheKeyCompletenessTest` |
| [T6](#t6-masking-risk-and-sensitivity-routing) | Masking, risk screen, sensitivity routing | `PayloadLeakageIT`, `RestrictedNeverReachesPublicModelIT` |
| [T7](#t7-streaming) | Streaming, `STREAM_CAPACITY` | `StreamingIT`, `StreamRunnerTest`, `StreamCapacityTest` |
| [T8](#t8-response-fields-d115) | Response fields (D1.1.5) | `ResponseFieldsIT` |
| [T9](#t9-prompt-registry-and-promotion-gate) | Prompts, evaluation gate, promotion | `PromptRegistryIT`, `PromotionTransactionIT`, `EvalGateIT` |
| [T10](#t10-outbox-kafka-and-the-aggregator) | Outbox, Kafka, aggregator, DLQ | `OutboxTransactionalIT`, `KafkaRelayIT`, `DlqIT`, `RollupIT` |
| [T11](#t11-resilience-and-rate-limits) | Resilience, tenant concurrency, rate limit | `ConcurrencyIsolationIT`, `RateLimitIT` |
| [T12](#t12-telemetry) | Metrics, traces, alert rules | `PrometheusEndpointIT`, `TracePrivacyIT`, promtool |
| [T13](#t13-ledger-export-and-judge) | Ledger export, advisory judge | `ExportIT`, `JudgeScoringIT` |
| [T14](#t14-console-and-golden-path) | Console and Playwright golden path | Vitest, `golden-path.spec.ts` |
| [T15](#t15-architecture-rules) | Architecture rules | `CoreIsFrameworkFreeTest`, `AggregatorIsIndependentTest` |

## T1 One call, one ledger row, idempotency

**Proves.** Every terminal path of a governed call writes exactly one append-only ledger row with no prompt or response
text. A repeated `Idempotency-Key` replays; the same key with a different body is 422; a missing key is 400.
**Run.** The default build, or the classes above with `-pl gateway-api`. Manual: `verify_guide.sh` Phase 1.
**Expected.** All green. `LedgerCompletenessTest` walks every outcome (OK, blocked, failed, abandoned stream) and counts rows.
**Failure modes.** A path that returns without a row fails the completeness test. A race on one key that makes two
provider calls fails `IdempotencyRaceIT`. Without Docker the IT classes error rather than skip.
**Talking points.** "Every outcome is a row, including refusals, so spend and refusals reconcile. The idempotency claim is
a database insert, so concurrency is decided by Postgres, not by the app."

## T2 Identity and tenant isolation

**Proves.** The tenant comes only from the JWT `tenant_id`. Wrong issuer, audience, signature, expiry, a missing tenant
or a missing `exp` is 401. A tenant header or body field is 400. Another tenant's invocation is 404. Token lifetime is not
capped by the gateway; the issuer chooses it (`ChatEndpointIT.tokenLifetimeIsTheIssuersChoice`,
`ServiceTokenIT.missingExpiryIsRejected`).
**Run.** `-Dit.test=ChatEndpointIT+ServiceTokenIT+TenantIsolationIT`.
**Expected.** Green. `ServiceTokenIT` uses a local key-set endpoint that imitates a shared issuer; a real realm is not tested here.
**Failure modes.** Dropping the explicit `exp` check fails the no-`exp` test (Spring's timestamp validator alone accepts a
token without `exp`).
**Talking points.** "Tenant is never client-supplied. A token without `exp` would never expire, so I added an explicit check and a test."

## T3 Unknown outcome, never retried

**Proves.** A timeout after the request was sent is `UNKNOWN_OUTCOME` (504): no retry, no failover, and the idempotency key
stays held. Release-blocking.
**Run.** `-Dit.test=UnknownOutcomeIT`. Manual: stub directive `[[stub:fail=UNKNOWN]]`.
**Expected.** Row status `UNKNOWN_OUTCOME`, null cost ("unknown is not zero"), provider called once.
**Failure modes.** Any retry loop that includes the post-send timeout makes the provider-call count 2 and fails.
**Talking points.** "A retry after the provider may have processed the call bills twice. I chose an honest unknown over a guess (ADR-12)."

## T4 Budget reservation

**Proves.** A reservation is taken after a cache miss and before the provider call; Postgres decides, Redis projects.
Concurrent calls cannot overspend; a settled reservation matches the ledger; a tiny limit gives 429 `BUDGET_BLOCKED`.
**Run.** `-Dit.test=BudgetReservationConcurrencyIT+BudgetStoreIT`; unit `BudgetArithmeticTest`.
**Expected.** Green. With the budget Redis down the call fails closed as 503 `GOVERNANCE_UNAVAILABLE`, nothing sent.
**Failure modes.** A lost update shows as total reserved above the limit.
**Talking points.** "Fail closed on the money path, fail open on the cache."

## T5 Caches

**Proves.** Exact cache always on, semantic cache opt-in per tenant; keys are tenant-namespaced and include everything that
changes the answer (settings, sensitivity level). A cache outage is fail-open (`CACHE_DEGRADED`).
**Run.** `-Dit.test=CacheControlsIT+SemanticCacheIT+CacheFailOpenIT`; unit `CacheKeyCompletenessTest`.
**Expected.** A second identical call is `CACHE_HIT_EXACT`; a different temperature is a miss; a purge makes the next call a miss.
**Failure modes.** A key missing one input fails the completeness test. Threshold tuning is evidence from
`SemanticThresholdEvalIT`, not a quality claim.
**Talking points.** "A cache key is a security boundary: tenant and sensitivity are part of it."

## T6 Masking, risk and sensitivity routing

**Proves.** Structured identifiers (card, IBAN, SSN, PAN, Aadhaar, email, phone) are masked before the provider sees them,
and the audit row stores types and counts only. Injection-style prompts are 422 `RISK_BLOCKED`. A RESTRICTED request goes
only to a model cleared for it, including on failover; otherwise 422 `SENSITIVITY_BLOCKED`. Release-blocking:
`RestrictedNeverReachesPublicModelIT`.
**Run.** `-Dit.test=PayloadLeakageIT+SensitivityRoutingIT+RestrictedNeverReachesPublicModelIT`; unit `PatternDetectorTest`, `SensitivityClassifierTest`.
**Expected.** Green. The public model records zero calls while the private model's breaker is forced open.
**Failure modes.** Detectors are patterns: a number format they do not know is not masked. The README says so.
**Talking points.** "Routing refuses rather than downgrades. Classification is only as good as the detectors, and I say that."

## T7 Streaming

**Proves.** SSE events `routed`, `token`, then `completed` or `error`. A client disconnect settles the row as
`PARTIAL_STREAM` with usage labelled `ESTIMATED`. A started stream is never retried. Refusals before the first byte are
plain JSON. `STREAM_CAPACITY` (503, Retry-After 1): when the stream executor refuses the writer task, the admitted stream
is abandoned, a `NOT_SENT` row is written and the reservation released (`StreamCapacityTest` for the response and the
`abandon()` call, `LedgerCompletenessTest.abandonedStreamIsNotSent` for the row and release).
**Run.** `-Dit.test=StreamingIT+StreamTimingIT`; unit `StreamRunnerTest`, `StreamCapacityTest`.
**Expected.** Green. The executor is one virtual thread per task, so a real refusal happens only during shutdown; load is
limited earlier by the tenant concurrency cap.
**Failure modes.** A leaked reservation after a cut stream stays `RESERVED` and fails `awaitReservation`.
**Talking points.** "A cut stream cannot say nothing happened, so it is never retried; usage is estimated and labelled."

## T8 Response fields (D1.1.5)

**Proves.** `dataSensitivity` on a `/chat` 200 and on the stream's final event equals the ledger row's. `firstTokenMs` is on
the stream's final event only, equals the row's, and is absent when no token was produced. A replay carries no level.
`SENSITIVITY_BLOCKED` names the level in `details` and never the matched value.
**Run.** `./mvnw -B -ntp -pl gateway-api -am verify -Dit.test=ResponseFieldsIT -Dtest=NoSuchTest -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false`
**Expected.** 5 tests, 0 failures (part of the 221 gateway-api ITs).
**Failure modes.** A response field that drifts from the row (for example a rounded `firstTokenMs`) fails the equality assertion.
**Talking points.** "The response and the ledger are checked against each other, so a caller never sees a value the audit
trail does not hold. The fields are additive and optional in the v1 contract."

## T9 Prompt registry and promotion gate

**Proves.** Prompt versions are immutable (database trigger). A system prompt needs a prompt admin. Template expressions are
refused. Promotion needs the right checksum and a passing evaluation run for that version, and writes its outbox event in
the same transaction.
**Run.** `-Dit.test=PromptRegistryIT+PromotionTransactionIT+EvalGateIT`; unit `PromotionPolicyTest`, `AssertionEvaluatorTest`;
`gateway-eval` alone: `./mvnw -B -ntp -pl gateway-eval -am test`.
**Expected.** Green. `verify_guide.sh` shows 409 `PROMOTION_EVAL_REQUIRED` until an evaluation passes.
**Failure modes.** Evaluation is deterministic property assertions, not answer quality (README, "What evaluation does not cover").
**Talking points.** "A prompt change is a deploy: checksummed, evaluated and promoted atomically."

## T10 Outbox, Kafka and the aggregator

**Proves.** Events leave through a transactional outbox (a ledger row and its event commit together), at-least-once, keyed by
tenant. The `usage-aggregator` deduplicates on `eventId`, rolls up usage, and dead-letters poison events with two-person
replay: `PLATFORM_OPERATOR` asks, `PLATFORM_ADMIN` decides, and the requester cannot approve.
**Run.** `-Dit.test=OutboxTransactionalIT+KafkaRelayIT`; aggregator: `./mvnw -B -ntp -pl usage-aggregator -am verify`
(`DlqIT`, `RollupIT`, `DuplicateDeliveryIT`, `AggregatorOutageIT`).
**Expected.** Green. `OutboxTransactionalIT` once failed on a shared-context race in CI and passed on retry (recorded in
`docs/PHASE_TRACKER.md`; the racy assertion was removed).
**Failure modes.** The Kafka container starts slowly; the first IT can time out on a cold Docker.
**Talking points.** "At-least-once plus consumer dedup, instead of claiming exactly-once across stores (ADR-16)."

## T11 Resilience and rate limits

**Proves.** Per-tenant concurrency cap (429 `TENANT_CONCURRENCY_LIMIT`, row `NOT_SENT`), overload responses, resilience
aspect order, per-tenant rate limit (429 `RATE_LIMITED`, no ledger row), and the shared Redis limiter with local fallback.
**Run.** `-Dit.test=ConcurrencyIsolationIT+RateLimitIT`; unit `OverloadResponseTest`, `ResilienceAspectOrderTest`, `TenantRateLimiterTest`.
**Expected.** Green. One tenant's burst does not affect another tenant.
**Failure modes.** Limits are config (`gateway.rate-limit.*`, `gateway.resilience.tenant-max-concurrent`); a test that
reads defaults breaks if they change.
**Talking points.** "Noisy-neighbour isolation is per tenant, and the refusal is cheap: no ledger write before the claim."

## T12 Telemetry

**Proves.** Prometheus exposes the series the alert rules query, on the management port only. Spans and metrics carry no
prompt text and bounded labels. Each alert rule fires in one case and stays quiet in another.
**Run.** `-Dit.test=PrometheusEndpointIT+TracePrivacyIT`; unit `MetricCardinalityTest`; rules: CI job `telemetry`
(promtool `test rules`, `check config`, amtool).
**Expected.** Green; promtool reports each rule test as SUCCESS.
**Failure modes.** A renamed metric makes an alert silently dead; the rule tests catch that.
**Talking points.** "Metrics have bounded labels; a tenant id is never a label."

## T13 Ledger export and judge

**Proves.** Export writes a text-free, tenant-prefixed file to object storage (S3 mock in tests; live S3 not run) and refuses
unsafe ids. The advisory judge never changes a gate result and is isolated from the deterministic score.
**Run.** `-Dit.test=ExportIT+ExportTenantIsolationIT+JudgeScoringIT`; unit `LedgerExportPolicyTest`, `JudgeIsolationTest`.
**Expected.** Green. Judge calibration against a real model was one live run on 8 hand-scored items (`docs/evidence/phase14/`).
**Failure modes.** Live tests are tagged and skip without a key (1 in `gateway-eval`, 3 in `gateway-adapters`).
**Talking points.** "A model grading a model is advisory only; the gate stays deterministic."

## T14 Console and golden path

**Proves.** Typecheck, 12 Vitest unit tests and the production build (CI `console`). The Playwright golden path (CI `e2e`):
prompt register, dataset, evaluate and promote through the console; calls visible in usage and the ledger explorer; a budget
round-trip; the live feed hint, a disconnect, missed calls and a reconnect that fills the gap from the ledger.
**Run.** Start the gateway on the stub (manual guide, section 0, plus the Redis URLs and
`GATEWAY_CONSOLE_ORIGINS=http://localhost:5173`), then `cd gateway-console && E2E_TENANT=tenant-console-$(date +%s) npm run e2e`.
**Expected (2026-11-18, stub).** `4 passed (21.0s)`.
**Failure modes.** CORS origin not set (feed blocked); a signing key the gateway does not trust (401 everywhere); on Windows,
host ports in the excluded range fail to bind (use ports above 30000).
**Talking points.** "The golden path found a real server bug: a closed tab kept a feed slot until the next heartbeat."

## T15 Architecture rules

**Proves.** `gateway-core` has no Spring, JPA, Redis or provider SDK; the aggregator shares no code with the gateway;
repository rules hold (`RepositoryRulesTest`).
**Run.** Part of the default build (ArchUnit).
**Expected.** Green. **Failure modes.** A new import in core fails the build and names the class.
**Talking points.** "Boundaries are tests, not conventions."

## Not covered by automated tests here

Live Bedrock figures, any Terraform `apply`, real SMTP delivery, live S3 export, any fine-tune. Each waits on credentials and
approval; the README and `PLATFORM_FACTS.md` section 7 say so.

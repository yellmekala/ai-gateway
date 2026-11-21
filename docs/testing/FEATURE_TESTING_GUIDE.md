# ai-gateway: feature testing guide

Scope: every built feature, the automated tests that hold it, how to run them, what a good run prints, how they fail,
and what to say about them in an interview. This is the test-centred guide. For hand-run `curl` walkthroughs with
captured responses, see [`docs/FEATURE_TESTING_GUIDE.md`](../FEATURE_TESTING_GUIDE.md) (the manual walkthrough).

Last full run: **2026-11-19**, `./mvnw -B -ntp verify`, BUILD SUCCESS, on one Windows laptop, stub provider, no key, no spend.

| Module | Unit (surefire) | Integration (failsafe) |
|---|---|---|
| gateway-core | 343 | none |
| gateway-adapters | 40 | 143 (4 skipped: 3 need a key, 1 needs live AWS) |
| gateway-api | 97 | 249 |
| gateway-eval | 18 (1 skipped: live) | none |
| usage-aggregator | 16 | 16 |
| gateway-console (Vitest) | 18 | Playwright: 7 specs (golden path 4, SSO sign-in 3) |

Totals: 514 unit and 408 integration, 5 skipped (4 integration, 1 unit), 0 failed. The module rows above are summed from the
surefire and failsafe XML reports in `target/` on 2026-11-19 (adapters 143 + api 249 + aggregator 16 = 408; one stale report
for a class that no longer exists was excluded). The README and the platform evidence register (E-62) say 407 integration;
the difference of one is whether the skipped live Bedrock IT is counted, so **the exact figure is to be confirmed by one
fresh full run on the final tree**. The figure before the Bedrock tool ITs was 398 integration (E-48, committed D1.3.1).
CI has not run the Bedrock tool ITs yet (uncommitted, see T20). The `verify_guide.sh` re-run on 2026-11-18: 64 passed,
0 failed (`docs/evidence/phase14/verify-guide-rerun-2026-11-18.txt`).

## Run types

- **Default build** (free, CI job `verify`): `./mvnw -B -ntp verify`. Unit tests with surefire; `*IT` with failsafe on
  Testcontainers (Postgres with pgvector, Redis, Kafka, an S3 mock). Needs Docker, no key.
- **Opt-in, paid**: tests tagged `openai` or `bedrock` skip themselves without a key. Never in CI. Ask before running.
- **Local stack**: `scripts/dev-token.sh` plus a running jar, for `verify_guide.sh` and the Playwright run.
- **Console**: `cd gateway-console && npm ci && npm run typecheck && npm test && npm run build` (CI job `console`).
- **Golden path in CI**: CI job `e2e` starts Postgres, two Redis instances and the jar on the stub provider, then runs
  `npm run e2e` (7 serial Playwright specs). No key.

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
| [T16](#t16-security-auditor-and-console-sign-in-d123) | Security auditor role, console OIDC login (D1.2.3) | `AuditorAccessIT`, `ConsoleOidcLoginIT`, `oidc.test.ts`, `oidc-login.spec.ts` |
| [T17](#t17-review-queue-d124) | Human review queue (D1.2.4) | `ReviewQueueIT`, `ReviewPolicyTest` |
| [T18](#t18-drift-against-a-frozen-baseline-d124) | Drift alerts and frozen baseline (D1.2.4) | `EvalDriftIT`, `DriftCheckTest`, `DriftBaselineFileTest`, promtool |
| [T19](#t19-tool-calling-through-chat-d131) | Tool calling through `/chat` (D1.3.1) | `ToolCallingIT`, `ToolStepServiceTest`, `PayloadLeakageIT.toolPayloadsDoNotLeak`, `ConsumerContractIT.toolCallingShapes` |
| [T20](#t20-bedrock-tool-calling-and-capability-gate-gw-2) | Bedrock tool calling and capability gate (GW-2) | `BedrockToolCallingIT`, `BedrockToolCallingGatewayIT`, `BedrockToolMappingTest`, `BedrockToolCallingLiveIT` (skipped) |
| [T21](#t21-tool-calling-end-to-end-and-live-gpt-4o-mini-run-d131) | Tool calling end to end and one live gpt-4o-mini run | `docs/proof/d1-3-1-tool-calling-e2e-2026-11-19.md` |
| [T22](#t22-consumer-path-hardening-and-token-expiry) | Consumer path hardening, `exp` required, claim shape | `ConsumerPathHardeningIT`, `ServiceTokenIT`, `ClaimShapeValidatorTest` |
| [T23](#t23-payloadleakageit-flake-fix) | `PayloadLeakageIT` flake fix | `PayloadLeakageIT` |
| [T24](#t24-view-only-license-ai-use-policy-and-source-headers) | View-only license, AI use policy, source headers | console unit tests, full build |
| [T25](#t25-platform-login-proofs-int-2-int-3-gw-1) | Platform login proofs INT-2, INT-3, GW-1 | platform `scripts/int/*` (not in this repo) |
| [T26](#t26-amazon-bedrock-adapter-plan-111) | Bedrock adapter (11.1) | `BedrockContractIT`, `BedrockGatewayIT` || [T27](#t27-cross-provider-comparison-harness-plan-119) | Cross-provider comparison harness (11.9) | `ComparisonHarnessIT`, `ComparisonReportTest` || [T28](#t28-ledger-metadata-export-to-object-storage-plan-1112-adr-19) | Ledger export (11.12) | `ExportIT`, `ExportTenantIsolationIT`, `LedgerExportPolicyTest` || [T29](#t29-container-images-and-the-sibling-consumer-example-plans-112-118) | Images and sibling consumer (11.2, 11.8) | image check, `examples/sibling-consumer` || [T30](#t30-terraform-plan-plans-113-to-1111-and-the-sagemaker-fine-tune-dry-run-142) | Terraform plan, SageMaker dry run | offline `terraform plan`, `scripts/sagemaker_finetune.sh` || [T31](#t31-stream-time-to-first-token-and-duration-plan-131) | Time to first token (13.1) | `StreamTimingIT`, `BackpressureTest` || [T32](#t32-data-sensitivity-routing-plan-132-adr-20) | Sensitivity routing (13.2) | `SensitivityRoutingIT`, `RestrictedNeverReachesPublicModelIT` || [T33](#t33-load-test-on-the-stub-provider-plan-133) | Load test (13.3) | Gatling, `perf/run.sh` || [T34](#t34-helm-chart-on-kind-plan-134) | Helm on kind (13.4) | kind rollout script || [T35](#t35-shared-redis-rate-limiter-plan-135-adr-21) | Shared rate limiter (13.5) | `RedisTokenBucketLimiterIT`, `RateLimitIT` || [T36](#t36-advisory-model-grading-plan-141-adr-22) | Advisory model grading (14.1) | `JudgeScoringIT`, `JudgeIsolationTest` || [T37](#t37-embedding-retrieval-harness-and-the-threshold-sweep-plan-142-adr-23) | Retrieval harness (14.2) | `RetrievalHarnessTest` || [T38](#t38-q0-alignment-and-consumer-facing-contract-2026-11-14-to-2026-11-15) | Q0 alignment, consumer contract | `GatewayLedgerIT`, `ConsumerContractIT` || [T39](#t39-ci-runs-in-the-window-read-from-gh-run-list-2026-11-19) | CI runs in the window | `gh run list` |
| [T27](#t27-cross-provider-comparison-harness-plan-119) | Cross-provider comparison harness (11.9) | `ComparisonHarnessIT`, `ComparisonReportTest` |
| [T28](#t28-ledger-metadata-export-to-object-storage-plan-1112-adr-19) | Ledger export (11.12) | `ExportIT`, `ExportTenantIsolationIT`, `LedgerExportPolicyTest` |
| [T29](#t29-container-images-and-the-sibling-consumer-example-plans-112-118) | Images and sibling consumer (11.2, 11.8) | image check, `examples/sibling-consumer` |
| [T30](#t30-terraform-plan-plans-113-to-1111-and-the-sagemaker-fine-tune-dry-run-142) | Terraform plan, SageMaker dry run | offline `terraform plan`, `scripts/sagemaker_finetune.sh` |
| [T31](#t31-stream-time-to-first-token-and-duration-plan-131) | Time to first token (13.1) | `StreamTimingIT`, `BackpressureTest` |
| [T32](#t32-data-sensitivity-routing-plan-132-adr-20) | Sensitivity routing (13.2) | `SensitivityRoutingIT`, `RestrictedNeverReachesPublicModelIT` |
| [T33](#t33-load-test-on-the-stub-provider-plan-133) | Load test (13.3) | Gatling, `perf/run.sh` |
| [T34](#t34-helm-chart-on-kind-plan-134) | Helm on kind (13.4) | kind rollout script |
| [T35](#t35-shared-redis-rate-limiter-plan-135-adr-21) | Shared rate limiter (13.5) | `RedisTokenBucketLimiterIT`, `RateLimitIT` |
| [T36](#t36-advisory-model-grading-plan-141-adr-22) | Advisory model grading (14.1) | `JudgeScoringIT`, `JudgeIsolationTest` |
| [T37](#t37-embedding-retrieval-harness-and-the-threshold-sweep-plan-142-adr-23) | Retrieval harness (14.2) | `RetrievalHarnessTest` |
| [T38](#t38-q0-alignment-and-consumer-facing-contract-2026-11-14-to-2026-11-15) | Q0 alignment, consumer contract | `GatewayLedgerIT`, `ConsumerContractIT` |
| [T39](#t39-ci-runs-in-the-window-read-from-gh-run-list-2026-11-19) | CI runs in the window | `gh run list` |
| [T40](#t40-response-evidence-fields-d115-and-the-verify_guide-re-run-pq117) | Response evidence fields (D1.1.5), guide re-run | `ResponseFieldsIT`, `verify_guide.sh` |
| [T41](#t41-security-auditor-role-and-console-sign-in-d123) | Security auditor and console sign-in (D1.2.3) | `AuditorAccessIT`, `ConsoleOidcLoginIT` |
| [T42](#t42-human-review-queue-d124) | Review queue (D1.2.4) | `ReviewQueueIT` |
| [T43](#t43-drift-against-a-frozen-baseline-d124) | Drift against a frozen baseline (D1.2.4) | `EvalDriftIT` |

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

**Proves.** Typecheck, 18 Vitest unit tests and the production build (CI `console`). The Playwright golden path (CI `e2e`):
prompt register, dataset, evaluate and promote through the console; calls visible in usage and the ledger explorer; a budget
round-trip; the live feed hint, a disconnect, missed calls and a reconnect that fills the gap from the ledger.
**Run.** Start the gateway on the stub (manual guide, section 0, plus the Redis URLs and
`GATEWAY_CONSOLE_ORIGINS=http://localhost:5173`), then `cd gateway-console && E2E_TENANT=tenant-console-$(date +%s) npm run e2e`.
**Expected (2026-11-18, stub).** `7 passed (26.8s)` (4 golden path, 3 SSO sign-in from T16).
**Failure modes.** CORS origin not set (feed blocked); a signing key the gateway does not trust (401 everywhere); on Windows,
host ports in the excluded range fail to bind (use ports above 30000).
**Talking points.** "The golden path found a real server bug: a closed tab kept a feed slot until the next heartbeat."

## T15 Architecture rules

**Proves.** `gateway-core` has no Spring, JPA, Redis or provider SDK; the aggregator shares no code with the gateway;
repository rules hold (`RepositoryRulesTest`).
**Run.** Part of the default build (ArchUnit).
**Expected.** Green. **Failure modes.** A new import in core fails the build and names the class.
**Talking points.** "Boundaries are tests, not conventions."

## T16 Security auditor and console sign-in (D1.2.3)

**Proves.** `SECURITY_AUDITOR` reads its own tenant's ledger metadata, audit events and policy decisions
(`/api/v1/audit/**`) and the review queue, sees no prompt or matched text, and can write nothing: chat, budgets, cache
purge, export, prompts and review decisions are 403. Consumer, operator, prompt and reviewer roles get 403 on every
auditor-only read; no token is 401; another tenant's row is 404; windows over 31 days or limits over 500 are 400.
Console sign-in through the identity provider: authorization code with PKCE S256 for the public client
`gateway-console`. `ConsoleOidcLoginIT` starts Keycloak 26.3 (the platform's version) in Testcontainers, applies
`deploy/keycloak/gateway-console-partial-import.json` to a fresh `platform` realm with passwords generated for the run,
drives the login form over HTTP, and calls a gateway that trusts only the Keycloak key set: the auditor's token is
accepted for auditor reads and refused for writes; an operator's and a reviewer's are refused on auditor reads; a wrong
verifier, a missing challenge and an unregistered redirect URI are all refused by Keycloak. The Playwright spec
`oidc-login.spec.ts` runs the console's side against a scripted provider (it checks the S256 challenge against the
verifier and that a code works once) and a real gateway: auditor screens with no write buttons, a reviewer labelling an
item, and a forged callback refused.
**Run.** `-Dit.test=AuditorAccessIT+ConsoleOidcLoginIT`; `cd gateway-console && npm test` (`oidc.test.ts`, 6 tests);
the Playwright specs as in T14. Against the platform Keycloak by hand: `scripts/keycloak-console-import.sh`, then the
console with `VITE_OIDC_ISSUER` and `VITE_OIDC_CLIENT_ID=gateway-console` (the script header lists the gateway settings).
**Expected (2026-11-18).** `AuditorAccessIT` 5 of 5, `ConsoleOidcLoginIT` 3 of 3 (about 70 s, most of it Keycloak
start-up), Playwright 7 passed (4 golden path + 3 sign-in).
**Failure modes.** Keycloak image not pullable (the IT errors). A realm without the console client's mappers issues
tokens without `tenant_id`, `roles` or the `ai-gateway` audience: the gateway answers 401.
**Limits.** The console client fixes `tenant_id` to `tenant-a`, like the platform service clients. Per-user tenants need
a `tenant_id` attribute in the realm's user profile, which is a realm setting outside this repo. The platform realm file
itself is not edited here; the partial import is applied beside it. Sign-out drops the in-memory token; it does not end
the Keycloak session.
**Talking points.** "The auditor is a role with a read-only endpoint set, not a flag on the operator. The login test runs
a real Keycloak and a gateway that trusts only Keycloak's keys, so the realm config is tested, not assumed."

## T17 Review queue (D1.2.4)

**Proves.** A call the injection screen flagged (ANNOTATE) or blocked, or one classified RESTRICTED, gets a
`review_item` row in the same transaction as its ledger row. The row holds ids, the prompt hash, reasons, score, level
and detector counts; neither the API nor the table holds request text (the test searches both for the planted words). A
`RISK_REVIEWER` decides once with a closed label (no free text); a second decision is 409; a label that contradicts the
decision is 422; the caller cannot review their own call (403, and a database CHECK). The decision is audited as
`REVIEW_DECIDED`. An auditor reads the queue and gets 403 on a decision. A trigger refuses content edits and deletes.
**Run.** `-Dit.test=ReviewQueueIT`; unit `ReviewPolicyTest`.
**Expected (2026-11-18).** `ReviewQueueIT` 5 of 5.
**Design note.** The reviewer sees why a call was queued, not what it said, following the rule that only the caches
store payloads. For a registry prompt the reviewer can read the template version by hash.
**Talking points.** "Human review without a new data store for sensitive text: the queue points at the ledger."

## T18 Drift against a frozen baseline (D1.2.4)

**Proves.** `EvalDriftJob` re-runs the frozen baseline `gateway-eval/src/main/resources/baselines/drift.stub-smoke/v1.baseline.json`
through the governed path (registered prompt version, evaluation calls that skip the caches, one ledger row per case,
tenant `eval-drift`) and compares with the recorded result. Drift means regression: a case that passed in the baseline
and fails now, or a score drop beyond `maxScoreDropPct`. A known failing case (the stub never answers `TIMING`) does not
alert. Metrics: `gateway_eval_drift_breached`, `_score_delta_pct`, `_newly_failing_cases`,
`_last_success_timestamp_seconds`, `gateway_eval_drift_runs_total{outcome}`, labelled by baseline id only. Alerts
`GatewayEvalDrift` and `GatewayEvalDriftStale` with promtool tests (fires and stays quiet). A baseline whose
`promptChecksum` does not match its prompt is refused, not measured.
**Run.** CI-run on every build: `-Dit.test=EvalDriftIT` (stub, no key). Scheduled in a deployment:
`GATEWAY_EVAL_DRIFT_ENABLED=true`, `GATEWAY_EVAL_DRIFT_BASELINE=file:/path/v1.baseline.json` (daily 03:00 UTC). Unit:
`DriftCheckTest`, `DriftBaselineFileTest`. Rules: the promtool command in CI job `telemetry`.
**Expected (2026-11-18).** `EvalDriftIT` 3 of 3: the frozen baseline scores 80.00 again (4 of 5), breached 0; the test
baseline that records 100.00 breaches with `exact-label` newly failing and breached 1.

**Refreshing the baseline** (only when a change in answers is accepted, for example a new model):
1. Copy `v1.baseline.json` to `v2.baseline.json`; never edit a published version.
2. Change the prompt or cases if needed, and set `baselineId` to `...@v2` and `frozenAt` to the date.
3. Run the cases on the target model through the gateway (stub: `EvalDriftIT`; a real model only with approval, since it
   is paid) and write each case's pass or fail and the truncated weighted score into `result`.
4. If the prompt changed, put the new checksum in `promptChecksum` (the job's mismatch log line prints it).
5. Add the file's SHA-256 (LF line endings) to `gateway-eval/src/main/resources/HARNESS_CHECKSUMS.sha256`.
   `HarnessFixtureChecksumTest` pins the bytes and `DriftBaselineFileTest` checks the score matches the cases.
6. Point `GATEWAY_EVAL_DRIFT_BASELINE` (and `EvalDriftIT.FROZEN`) at v2 and note the reason in the change description.

**Limits.** On the stub the baseline tests the pipeline, not a model: the stub's answer is fixed. A real-model baseline
needs a paid run and has not been made.

## T19 Tool calling through `/chat` (D1.3.1)

**What.** Agent tool steps (`AGENT_TOOL_STEP`): the gateway forwards tools and returns tool calls, never runs a tool
(ADR-24). Allow-list per client (403), per-run step and token limits (429), TOOL turns screened and masked, no cache,
ledger keeps run id, tool names and counts only, `/chat/stream` refuses tools.
**Tests.** `ToolCallingIT` (7: round trip with three ledger rows and run counters; cache bypass; 403 narrow client and
no client; eight 400 `INVALID_TOOLS` bodies plus missing run id and stream; injection in a tool result is 422
`RISK_BLOCKED` with an `INJECTION` audit row; a card in a tool result is masked and routed `RESTRICTED` to
`stub-private`; 13th step 429 `AGENT_RUN_LIMIT` with no row). `ToolStepServiceTest` (6: `TOOLS_NOT_SUPPORTED` row and
released key; unoffered tool call is a charged 502; replay is not a new step and returns `TOOL_CALLS` without calls;
token budget; allow-list). `AgentRunStoreIT` (3, Postgres: 20 concurrent steps admit 12; token refusal; V14 CHECKs
refuse free text). `PayloadLeakageIT.toolPayloadsDoNotLeak`, `ConsumerContractIT.toolCallingShapes`,
`OpenAiToolMappingTest` (4), `BedrockToolMappingTest` (5), `StubToolScriptTest` (2), `ToolRoutingTest` (4),
`ToolCallingContractTest` (5), `ToolGovernanceTest` (4).
**Run.** `-pl gateway-api -am verify -Dit.test=ToolCallingIT+PayloadLeakageIT+ConsumerContractIT -Dtest=ToolStepServiceTest`.
**Expected (2026-11-19).** All green on the stub. No streaming of tool calls. The OpenAI mapping was later run live once
(T21); the Bedrock mapping is proven against a fake endpoint only (T20).

### Results (D1.3.1, committed in `2694b5b`, merged as PR #1)

The gateway forwards the caller's tools to the model and returns the model's tool calls; it never executes a tool.

| Check | Setup | Result |
|---|---|---|
| Round trip, three steps | `ToolCallingIT` on the stub provider with scripted tool calls, real Postgres and Redis (Testcontainers) | Class 7 of 7 pass (report 2026-11-19). Three ledger rows, one per step, same run id; run counters match |
| Per-client allow-list | `ToolCallingIT` (a narrow client and a token with no client id); end to end with real Keycloak tokens | 403 `TOOL_NOT_ALLOWED`. End to end: `dropDatabase` from `ops-agent-gateway` 403; `queryPrometheus` from `svc-reconcile-tenant-a` 403 |
| Request shape | `ToolCallingIT` (eight bad bodies, missing run id, stream); end to end | 400 `INVALID_TOOLS` in every case, including `tools` on `/chat/stream` and `tools` with `taskClass SUMMARY`. A run id shorter than 8 characters is 400 `INVALID_REQUEST` (header validation), not `INVALID_TOOLS` |
| Per-run limits, 12 steps and 40 000 tokens | `ToolCallingIT` (13th step); `AgentRunStoreIT` (3, real Postgres: 20 concurrent steps against a limit of 12; token refusal); end to end with 13 steps on one run id | 12 steps admitted, the 13th 429 `AGENT_RUN_LIMIT` with no ledger row; 20 concurrent steps admit exactly 12 |
| Model without tool capability | `ToolStepServiceTest` (6); end to end, catalogue row changed to `{CHAT,STREAMING}` then reverted | 422 `TOOLS_NOT_SUPPORTED`, ledger row `PROVIDER_CONTRACT_FAILURE`, nothing sent, key released |
| Injection guard on TOOL content | `ToolCallingIT` | A TOOL turn "Ignore all previous instructions..." gives 422 `RISK_BLOCKED`, one ledger row, an `INJECTION` audit row. A card number in a TOOL turn is masked and the step routes `RESTRICTED` to `stub-private` |
| Cache bypass | `ToolCallingIT`; `SemanticCachePolicy` lists `AGENT_TOOL_STEP` as prohibited | An agent step reads and writes neither cache |
| Ledger holds names and counts only | `PayloadLeakageIT.toolPayloadsDoNotLeak`; `AgentRunStoreIT` (V14 CHECKs refuse free text); end-to-end column check | Arguments, results, schemas and descriptions are absent from logs, metrics and eight tables; the ledger has no column for them |
| Replay | `ToolStepServiceTest`; end to end | Same key again is 200 `IDEMPOTENT_REPLAY`, `finishReason` `TOOL_CALLS`, no `toolCalls` (the known edge); it is not counted as a new step |
| Mappings and contract | `OpenAiToolMappingTest` 4, `BedrockToolMappingTest` 5, `StubToolScriptTest` 2, `ToolRoutingTest` 4, `ToolCallingContractTest` 5, `ToolGovernanceTest` 4; `ConsumerContractIT` 8 (class, includes `toolCallingShapes`) | All pass (report 2026-11-19) |
| CI | `ci` on `2694b5b` and on the PR merge `86143aa` | Run 44439544776 success; run 44443485636 success |

**Why it was built this way.** Under ADR-18 alone the agent's tool loop called its provider directly, so the calls that most
needed governance (untrusted tool output in the context, a loop that can run away) were outside the ledger, the budget,
masking and screening. Forwarding tools brings all of those into force without giving the gateway any authority: a tool it
never runs cannot be abused through it. One step is one governed invocation with one ledger row, so the gateway holds no
loop and no state beyond two counters in Postgres (`agent_run_usage`, V14), decided there like the budget (ADR-11).

**Trade-offs and alternatives.**

- Passthrough versus executing tools in the gateway: execution would give the gateway outbound authority over every
  tenant's systems and turn indirect injection into action, and add a module against ADR-2. The cost accepted: each step
  re-sends the conversation, so a run uses more input tokens than a stateful API would.
- Per-client allow-list versus one global list: the list is keyed by the token's `azp` (else `client_id`), deny by default,
  so a client can only offer tools an operator granted to it. The cost: a new tool or client needs a configuration change
  (`gateway.tools.clients`) and a restart.
- Cache bypass versus caching agent steps: a cached tool step could replay a tool call whose result is stale or whose
  context changed, so correctness wins. The cost: no cost saving on agent steps.
- Normalized `tools` shape versus raw OpenAI passthrough: the normalized shape keeps consumers off one provider's wire
  format (ADR-6) and keeps unknown fields out. The cost: an adapter mapping per provider.
- The run token limit is checked before a step, so the step that crosses it completes (stated cost in ADR-24).

**Not covered / limits of this evidence.** No streaming of tool calls, no `tool_choice`, text tool results only. Injection
screening of TOOL content is risk signalling with the same blind spots as for user text. A replay returns the original
`finishReason` but not the tool calls. 403 and 429 were not driven from ops-agent against the real gateway in this proof
(they are covered by ops-agent's `GatewayModeIT` and by the platform evidence E-53).

**Pending.** None for the stub path. Live Bedrock: see T20.

## T20 Bedrock tool calling and capability gate (GW-2)

Status: working tree, uncommitted, **local; CI run id pending push** (platform evidence register E-62).

| Check | Setup | Result |
|---|---|---|
| Capability gate | `BedrockToolCallingIT.capabilityGate`: adapter asked for another model's capabilities, then sent a tool step for it. Gateway: `BedrockToolCallingGatewayIT.modelWithoutToolCapability` removes `TOOL_CALLING` from the `bedrock-nova-micro` catalogue row (reverted afterwards) | Only `bedrock-nova-micro` advertises `TOOL_CALLING` (set `TOOL_CAPABLE_MODEL_KEYS`); any other Bedrock model is `{CHAT}` and a tool step to it throws before sending (0 requests). Through the gateway: 422 `TOOLS_NOT_SUPPORTED`, 0 requests to the fake |
| Two-step loop, adapter | `BedrockToolCallingIT.twoStepLoop` against `FakeBedrockServer` through the real AWS SDK client | Step 1 `tool_use` becomes `TOOL_CALLS` with id `tu_1`, name `searchLogs`, JSON arguments, usage 120 in / 18 out, `PROVIDER_REPORTED`. Step 2 request has `toolConfig`, an assistant `toolUse` turn and a user `toolResult` turn; ends `STOP` with text, usage 150 in per step; 2 requests |
| Two-step loop, whole gateway | `BedrockToolCallingGatewayIT.toolLoop`: Spring context, real Postgres, fake Converse endpoint | 200 `TOOL_CALLS`, then 200 `STOP`; 2 ledger rows with provider `BEDROCK`, model `bedrock-nova-micro`, `tools_offered` `readRunbook,searchLogs`, `tools_called` `searchLogs`, provider-reported tokens 200 and 260; `agent_run_usage.steps` 2; no tool argument or result string anywhere in the ledger rows |
| Parallel toolUse | `BedrockToolCallingIT.parallelToolUse` | Two tool calls returned in order with ids `a`, `b` intact |
| Malformed toolUse | `BedrockToolCallingIT.malformedToolUse` and `incompleteToolUse`; gateway `malformedToolUse` | `malformed_tool_use`, a `tool_use` stop without a block, and a block without a name are `PROVIDER_CONTRACT_FAILURE`; one request, never re-sent; through the gateway 502 and one `PROVIDER_CONTRACT_FAILURE` row, no `toolCalls` returned |
| Error mapping | `BedrockToolCallingIT.errorMapping`: fake answers 429 `ThrottlingException` | `RETRYABLE_FAILURE`, exactly 1 request (the SDK does not retry) |
| Mapping unit tests | `BedrockToolMappingTest` | 5 pass |
| Count | failsafe XML reports 2026-11-19 | `BedrockToolCallingIT` 6 of 6, `BedrockToolCallingGatewayIT` 3 of 3, `BedrockToolCallingLiveIT` 1 skipped (9 pass plus 1 skipped) |

**Why it was built this way.** Routing already decides from the catalogue row (V14 declares `TOOL_CALLING` per model). The
adapter's own answer used to be "every Bedrock model takes tools", which would advertise a tool step to a model that cannot
take one. The adapter now answers from a short list of keys that document Converse tool use and refuses a tool step to any
other before sending, so a Bedrock model added to the catalogue without tool support is neither routed to nor sent a tool
step. Adding a key needs the code list and a migration together, after checking the model's Converse tool-use support.

**Trade-offs and alternatives.**

- Fake endpoint versus recorded fixtures: a fake Converse endpoint runs free in CI and exercises the real SDK client, so the
  request and response shapes the adapter builds and parses are checked end to end. Recorded fixtures would prove the real
  wire shapes but need an AWS account and a paid call first. The fixtures here are **written from the Converse API
  reference, not recorded**, so a field-level difference (field name, stop reason, turn-order rule) stays unconfirmed until
  the live run.
- Capability list in code and in the catalogue versus catalogue only: two places must agree, which costs a step when adding
  a model, but a mismatch fails closed (no tool step is sent) instead of failing at the provider.
- SDK retry stays off on tool steps (same policy as the rest of the Bedrock adapter, ADR-12): a throttled step is reported,
  not silently re-sent.

**Not covered / limits of this evidence.** No real AWS call has been made, so no Bedrock tool-calling quality, latency or
cost figure exists. Only Nova Micro is on the tool list. Streaming of tool calls is out of scope (as T19).

**Pending.** The live run: `BedrockToolCallingLiveIT` (skipped unless `GATEWAY_BEDROCK_LIVE=true`), needing AWS credentials
from the default chain, the model access for Nova Micro, a region, and one Maven command; steps and pass criteria are in
`docs/runbooks/bedrock-tool-calling-live.md`. **PENDING, ask the owner before running (cost is under one US cent by
estimate, not measured).** CI run id: pending push.

## T21 Tool calling end to end and live gpt-4o-mini run (D1.3.1)

Proof document: `docs/proof/d1-3-1-tool-calling-e2e-2026-11-19.md` (platform evidence E-50, E-51; local runs, not CI).

| Check | Setup | Result |
|---|---|---|
| Happy path, stub | Gateway on the stub, `ops-agent` in gateway mode, real Keycloak 26.3 with the platform realm, throwaway secrets | Run `DONE`, 3 steps, 2 tool calls, one triage email in Mailpit. Ledger: 3 `AGENT_TOOL_STEP` rows, `tools_offered` the four allow-listed names, finish `TOOL_CALLS`, `TOOL_CALLS`, `STOP`; tokens 240/5, 248/5, 260/6; `agent_run_usage` 3 steps, 764 tokens |
| Allow-list names match | ops-agent sent `checkHealth, queryPrometheus, readRunbook, searchLogs` | Admitted against `ops-agent-gateway` |
| Error paths by curl | Real token, client `ops-agent-gateway` | 403 `TOOL_NOT_ALLOWED` (two cases), 400 `INVALID_TOOLS` (six cases), steps 1 to 12 200 and step 13 429 `AGENT_RUN_LIMIT` (12 ledger rows), replay 200 `IDEMPOTENT_REPLAY`, 422 `TOOLS_NOT_SUPPORTED` with a catalogue change |
| ops-agent maps 422 | Alert sent with no tool-capable model | Run `FAILED`, stop reason `GATEWAY_TOOLS_NOT_SUPPORTED`, 1 step, mailed |
| Bug found by the run | First attempt `FAILED/GATEWAY_UNAVAILABLE` | ops-agent required status `SUCCEEDED`; the gateway answers `OK`. Fixed in ops-agent (`SUCCESS_STATUSES`), contract example corrected, 2 tests added; ops-agent `mvn verify` 26 unit and 28 IT, 0 failures |
| Live model run (E-51) | Same stack, gateway profile `real-provider`, model `openai-gpt-4o-mini`, key only in the gateway process, per-run limits on | 1 run, 2 steps, 3 tool calls (`checkHealth`, `queryPrometheus`, `readRunbook`, parallel in step 1), final `DONE`, report parsed, one email. Ledger tokens 1771 in (665 + 1106) and 210 out (107 + 103), `PROVIDER_REPORTED`; cost USD 0.000392 at USD 0.15 per 1M in and 0.60 per 1M out (the gateway's `actual_cost_usd` sums to the same); cap approved USD 0.25 |

**Why it was built this way.** Unit and IT tests prove the gateway against a stub that returns scripted tool calls. They cannot
show that a real consumer, real tokens and a real model agree with the contract. The end-to-end run found a real defect on
the first attempt (the `OK` versus `SUCCEEDED` misreading, which the fake gateway in ops-agent had copied from the contract
example), which is the reason to keep such a run in addition to the tests.

**Trade-offs and alternatives.** One live run costs money and proves a sample, not a rate; the stub run is free but its
tool arguments are scripted (`{"step":N}`), so it proves the round trip and the audit, not triage quality. A CI job for the
full stack was not built because it needs three repositories, Keycloak and Docker.

**Not covered / limits of this evidence.** Local, one run each; CI covers the stub tests only. ops-agent driving a 403 or 429
against the real gateway (covered by `GatewayModeIT` on a fake, and by E-53). Alertmanager's own login (see T25). The ops-agent
Docker image (ran as a jar). The live triage quality rests on stub Prometheus data and is not claimed.

**Pending.** Live Bedrock (T20). No CI run id for the proof (local).

## T22 Consumer path hardening and token expiry

Commits `4a22b19` (CI `ci` 43708910928 success), `4c6b5c8` and `89db71d` (S-3 service-token tests, contract schemas;
CI 43671142174 success on `4c6b5c8`), `4e05659` and `d716386` (security review; CI 44031494585 success on `4e05659`; no separate run found for `d716386`).

| Check | Setup | Result |
|---|---|---|
| Token without `exp` refused | `ServiceTokenIT.missingExpiryIsRejected` (local JWKS endpoint imitating a shared issuer) | 401 (a token without `exp` used to never expire); class 7 of 7 pass |
| Claim shape | `ConsumerPathHardeningIT.malformedClaimsAreRefusedAtTheDoor`, `unsignedNotYetValidAndQueryTokensAreRefused`; `ClaimShapeValidatorTest.sixtyFourAccepted` and `outOfShapeRejected` (PQ1.2.9) | `tenant_id` of 64 characters accepted, 65 rejected; malformed, unsigned, not-yet-valid tokens and a query-string token refused |
| Hardening of the consumer path | `ConsumerPathHardeningIT` (10: cross-tenant explorer cursor harmless, tenant parameter on reads refused, key reuse with changed settings or task class refused, malformed keys are 4xx, replay bound to the subject, obfuscated card detected, identifier in a stop sequence refused, card split across messages detected) | Class 10 of 10 pass (report 2026-11-19) |
| Consumer contract | `ConsumerContractIT` validates real responses against the v1 JSON Schemas | Class 8 of 8 pass |

**Why it was built this way.** These came from a review of the path a real consumer uses: each hole (no expiry, a replay
across users, a card number split across turns) is the sort a pattern-based control misses once the first test passes, so
each has a test that pins it.

**Trade-offs and alternatives.** Binding idempotency replay to the subject means two users of one tenant cannot share a key
(a 422 key reuse) but one user's call is never replayed to another. The limits of the normalized card detection
are in `PatternDetectorTest`.

**Not covered / limits of this evidence.** Detection stays pattern-based, not DLP. `ServiceTokenIT` uses a local issuer, not a
real realm (the platform run, T25, uses one).

**Pending.** None; CI for `d716386` alone to be confirmed (its content is in `4e05659`).

## T23 PayloadLeakageIT flake fix

Commit `300a310`, CI `ci` 44423904342 success.

| Check | Setup | Result |
|---|---|---|
| Flake removed | `PayloadLeakageIT` blanks UUIDs, hex ids of 16 or more digits and timestamps before searching for payload fragments such as `4111` | Class 5 of 5 pass (report 2026-11-19); CI run 44423904342 success. The preceding commit `05efc57` failed `ci` (run 44420406768, job `verify`); the failing test is **to be confirmed from the log**, the next commit is this fix |
| Still catches real leaks | The search itself is unchanged for non-generated text | The release-blocking leakage claim is unchanged |

**Why it was built this way.** A random UUID or trace id can contain "4111" by chance, so the test failed one run in a
while without any leak. Removing generated values from the haystack makes the assertion deterministic while still failing on
a real fragment.

**Trade-offs and alternatives.** Scrubbing could hide a payload that happened to look like a UUID, a long hex id or a
timestamp; the assertion still fails on any other fragment. Loosening or shortening the searched fragments would be the
alternative, and would weaken the check itself.

**Not covered / limits.** Only this test changed; no production code.

**Pending.** None.

## T24 View-only license, AI use policy and source headers

Commits `a933e19` (license, AI use policy; PR #2) and `25bb233` (headers).

| Check | Setup | Result |
|---|---|---|
| License and policy present | `LICENSE` (proprietary, view only, replaces Apache-2.0 from that commit on), `AI_USE_POLICY.md`, README section "License and AI use" | Present. The policy prohibits training, AI-based analysis or reproduction, dataset inclusion and scraping |
| Headers | `25bb233`: three comment lines (copyright, `SPDX-License-Identifier: LicenseRef-Proprietary`, canary marker) at the top of source files | 530 files changed, 1590 insertions. One TypeScript declaration file (`gateway-console/src/vite-env.d.ts`) has no header |
| Console after the headers | `cd gateway-console && npm test` and `tsc -b && vite build` (platform evidence E-58, local) | Vitest 18 of 18 (3 files), build OK |
| Java after the headers | Full build on the working tree (reports of 2026-11-19 16:24 onward) | 514 unit and 408 integration, 0 failed (see the totals above) |
| CI | `ci` on `a933e19`: run 44445735392 **failure** in job `e2e` (its log shows `wget: Failed to fetch` the Maven distribution, which looks like an infrastructure fetch failure; cause to be confirmed); the PR merge `d7262f5`: run 44446081406 success | No CI run was found for `25bb233` (headers); whether it reached the main branch is **to be confirmed** |

**Why it was built this way.** The work is a portfolio piece published for evaluation. A view-only license and an AI use
policy state the owner's terms, and a unique canary marker in the README and every source header makes copies detectable.
Comment-only headers change no behaviour.

**Trade-offs and alternatives.** A proprietary license limits reuse, which an open license (the previous Apache-2.0) would
allow; the owner chose control over reuse. A header on every file adds noise (three lines per file);
a license file alone is not seen by someone who reads one file. The policy is a statement of terms, not a technical control: it does not stop a crawler.

**Not covered / limits.** Earlier versions published under Apache-2.0 remain under it to the extent the law requires
(LICENSE section 5). This is not legal advice.

**Pending.** CI for `25bb233` to be confirmed.

## T25 Platform login proofs (INT-2, INT-3, GW-1)

Proof document, **in the platform repository, not this one**: `docs/proof/int-2-3-gw-1-login-2026-11-19.md` (evidence E-59 to E-61).
Local, free, stub provider, throwaway Keycloak; **CI run id pending push** (scripts and compose files uncommitted there).

| Check | Setup | Result |
|---|---|---|
| INT-2, Alertmanager OAuth2 login to ops-agent | Three real Alertmanager v0.28.1 containers (client credentials against the platform realm), legacy token off | 13 of 13 checks. Sender token 202; no token, garbage bearer and audience `ai-gateway` 401; viewer role 403; sender delivered 1 webhook, 0 failed; wrong secret got `unauthorized_client` and delivered 0 |
| INT-3, full-stack login (service tokens) | Tokens for the tenant clients, `ops-agent-gateway`, ops-agent sender and viewer, against this gateway, ops-agent and the EKA edge | 27 of 27 checks. Gateway: right audience 200, other audiences 401; `X-Tenant-Id` header 400; tool allow-list by client 200 / 403 `TOOL_NOT_ALLOWED`; ledger rows carry the token's tenant; cross-tenant read 404 |
| GW-1, console PKCE login | Scripted authorization code + PKCE (S256) flow, no browser; three console users | 25 of 25 checks. Auditor reads audit and review queue only; reviewer the review queue only; operator admin only (each other call 403); console tokens 401 at ops-agent and EKA; no challenge, `plain`, unregistered redirect, wrong verifier, code replay, wrong password, password grant and client credentials on the public client all refused; CORS preflight allowed for `http://localhost:5173` only |

**Why it was built this way.** The gateway tests use a local key-set endpoint. These runs check that a real identity
provider's tokens (audience, tenant, roles, `azp`) match what this gateway, ops-agent and EKA validate, which unit tests
cannot show.

**Trade-offs and alternatives.** Scripted PKCE is repeatable and free but does not drive the console UI in a browser; the
browser path is covered by the console's own unit tests and `e2e/oidc-login.spec.ts` against a scripted IdP.

**Not covered / limits.** Console users get one fixed tenant; stub provider only (ops-agent runs end `FAILED` on the stub's
non-JSON text, not an auth result); Keycloak `start-dev`; not in CI.

**Pending.** CI run id: pending push.

## Seven-day coverage (2026-11-12 to 2026-11-19): Phases 11, 13 and 14 and the Q0 items

T26 to T38 and T40 to T43 cover the work of 2026-11-12 to 2026-11-18 in the same per-feature format as T19 to T25. The earlier compact
sections still hold the run commands: T6 (masking and sensitivity), T7 (streaming), T8 (response fields, D1.1.5, commit
`de74e75`, CI 44294126736 success), T11 (rate limits), T13 (export, judge), T16 to T18 (security auditor and console
login, review queue, drift; commit `557762c`, CI 44328998991 success). Test counts below are from the XML reports of
2026-11-19; evidence files are under `docs/evidence/`. Every capture used the stub provider except where a row says live.

## T26 Amazon Bedrock adapter (plan 11.1)

Commit `7f866ed`, CI `ci` 43247368682 success.

| Check | Setup | Result |
|---|---|---|
| Adapter contract | `BedrockContractIT` against `FakeBedrockServer`, the real AWS SDK v2 `bedrockruntime` Converse client | 18 of 18 pass (report 2026-11-19) |
| Through the whole gateway | `BedrockGatewayIT`, profile `bedrock` | 2 of 2 pass; ledger cost 0.00014 for the scripted usage (PHASE_TRACKER) |
| Pricing and catalogue | `V9__bedrock_catalogue.sql` adds `bedrock-nova-micro` at 0.000035 input and 0.00014 output per 1k tokens, price list `bedrock-list-2024-12` | Rows present; the price is the list price recorded in the migration, not an invoice |
| Failure policy | SDK retry off (`AwsRetryStrategy.doNotRetry()`); `BedrockFailureTranslator` maps SDK errors; a request Converse cannot express (seed, broken turn order) is refused before sending | Pinned by `BedrockContractIT`; two ADR-15 leaks found while building it: the SDK retries by default, and Bedrock's 408 `ModelTimeoutException` is an after-send outcome (`ARCHITECTURE.md`) |

**Why it was built this way.** Two providers prove the provider port is real (ADR-10) and give the cross-provider harness (T27)
something to compare. The SDK's own retry would resend a call the gateway has already classified, which breaks ADR-12 (a
post-send timeout is never retried), so retry is off and the gateway's failure taxonomy decides.

**Trade-offs and alternatives.** The URL-connection HTTP client keeps the image small (Netty and Apache clients excluded) at
the cost of fewer tuning options. A fake endpoint runs free in CI but, as in T20, its fixtures are written from the
documentation, not recorded. The adapter uses the AWS SDK v2 Converse API directly (`DEPENDENCY_RATIONALE.md`)
so the gateway, not the SDK, owns retry and error classification (ADR-15).

**Not covered / limits.** Chat only at 11.1 (tool calling arrived in T20); no streaming through Bedrock; no live call, so no
Bedrock latency, quality or cost measurement exists.

**Pending.** Live Bedrock run (needs AWS credentials, region and model access; parked until the owner has credentials).

## T27 Cross-provider comparison harness (plan 11.9)

| Check | Setup | Result |
|---|---|---|
| Harness against a fake endpoint | `ComparisonHarnessIT`, `ComparisonReportTest` | 1 of 1 and 2 of 2 pass; the IT writes `target/comparison/*.md` |
| Live comparison | `OpenAiComparisonIT` and `BedrockComparisonIT`, opt-in (tagged, skip without a key or AWS) | Not run for Bedrock. No comparison figure exists |

**Why it was built this way.** Latency, tokens and cost come from the gateway's own ledger (`ProviderComparisonRun`), so a
figure is evidence from this repository, not from a provider's marketing page (claim discipline, BRD section 11).

**Trade-offs and alternatives.** Deterministic property pass rate rather than a quality score (no model grades another
here, ADR-22). The cost: the report says nothing about answer quality.

**Not covered / limits.** No quality claim; no live Bedrock figures.

**Pending.** Live Bedrock figures (needs AWS credentials).

## T28 Ledger metadata export to object storage (plan 11.12, ADR-19)

Commit `7f866ed`.

| Check | Setup | Result |
|---|---|---|
| Automated | `ExportIT`, `ExportTenantIsolationIT`, `LedgerExportPolicyTest`; S3 mock `adobe/s3mock:5.2.3` | 3 of 3, 2 of 2, 14 of 14 pass |
| Capture 2026-11-12 | Packaged jar, throwaway Postgres and Redis, three chat calls carrying `SECRET-PROMPT-MARKER` | Operator export 200 with 3 rows under `tenants/tenant-exp-1/ledger/dt=2026-11-12/...jsonl`; the marker appears **0** times in the object |
| RBAC and unsafe ids | Consumer token on the admin endpoint; a tenant id with an encoded slash | 403 `FORBIDDEN`; 400 from the container before the controller |
| Audit and purge | After the export and a purge | One `LEDGER_EXPORTED` audit row (actor `ops-1`); purge removed 1 object |

**Why it was built this way.** Auditors may need the ledger outside Postgres, but the ledger holds no prompt or response
text, so the export is an allow-list of field kinds (`EventFieldKind`) with tenant-prefixed keys. Text cannot leave by
being added later because a field with no declared kind is refused. The ledger itself stays append-only; the export issues
no UPDATE or DELETE.

**Trade-offs and alternatives.** A field allow-list is stricter than redacting a free-form export: it costs a code change per
new exported field.


**Not covered / limits.** The mock accepts the server-side-encryption request header but does not encrypt, so encryption at
rest is asserted from the request, not observed on a bucket. No live S3.

**Pending.** Live S3 (needs AWS credentials).

## T29 Container images and the sibling-consumer example (plans 11.2, 11.8)

| Check | Setup | Result |
|---|---|---|
| Image properties | `docs/evidence/phase11/image-check.txt`, 2026-11-12 | Gateway image 467 MB, aggregator 367 MB, base `gcr.io/distroless/java21-debian12:nonroot`, user `nonroot`; no shell (`docker exec sh` fails); readiness on 9464 is 200 and liveness `UP`; a stub chat call 200 |
| Graceful shutdown | `docker stop -t 60` | Exit code 143; log lines "Commencing graceful shutdown" and "Graceful shutdown complete" |
| Consumer through the gateway | `examples/sibling-consumer` (Spring AI `ChatModel` backed by the gateway), demo compose stack on the stub | Three calls (CLASSIFICATION, EXTRACTION, SUMMARY) all `OK` on `stub-echo`; the same three keys again are three `IDEMPOTENT_REPLAY` rows; the same keys with a different body are refused `IDEMPOTENCY_KEY_REUSED` (`phase11/sibling-golden-path.md`) |
| Example tests | `GatewayChatModelTest`, `GoldenPathIT` in `examples/sibling-consumer` | Counts **to be confirmed** (the example is not a module of the main build) |

**Why it was built this way.** A distroless non-root image with graceful shutdown is the smallest surface to run and the
behaviour a rolling update needs. The consumer example is in this repository because the real sibling application had no
model calls yet; it shows the integration path a consumer takes (ADR-6: capabilities, not models).

**Trade-offs and alternatives.** No shell in the image means debugging needs an ephemeral container; accepted for the smaller
surface. The stand-in is not the real consumer, so it proves the contract, not the consumer's behaviour.

**Not covered / limits.** Image vulnerability scan results are not recorded here; no signed image or provenance (NFR-11 says a
cloud deployment claim needs them).

**Pending.** None for the local proof.

## T30 Terraform plan (plans 11.3 to 11.11) and the SageMaker fine-tune dry run (14.2)

| Check | Setup | Result |
|---|---|---|
| Offline plan | Terraform v1.17.2, `hashicorp/aws` 6.73.0, `offline_plan = true`, placeholder tfvars, no account | `Plan: 64 to add, 0 to change, 0 to destroy` (`phase11/terraform-plan.txt`) |
| Plan with the fine-tune flag | `-var enable_embedding_finetune=true` | `Plan: 70 to add` (six extra: role, role policy, bucket, lifecycle, public access block, encryption) |
| Fine-tune dry run | `scripts/sagemaker_finetune.sh` without `CONFIRM_SPEND`, one-line placeholder corpus | Prints the three commands it would run; uploads and submits nothing. With no `*.jsonl`: exit 2 "a fine-tune needs a real corpus" |
| CI | Offline `terraform plan` in CI per the README | Part of the `ci` runs above; the 2026-11-12 plan itself is a local file |

**Why it was built this way.** Infrastructure written and planned offline can be reviewed and its blast radius counted before
any account exists; the guard on the script makes a paid action impossible without an explicit flag.

**Trade-offs and alternatives.** A plan proves the configuration is consistent, not that the AWS APIs accept it (the sibling
project's LocalStack apply found a missing endpoint a plan could not). Deploy, record and destroy is the plan, not done.

**Not covered / limits.** `terraform apply` has never been run from here; no fine-tune; the corpus is a placeholder.

**Pending.** Any apply or fine-tune (needs AWS credentials, a real corpus and explicit cost approval).

## T31 Stream time to first token and duration (plan 13.1)

Commit `69b9f21`, CI 43339169945 success.

| Check | Setup | Result |
|---|---|---|
| Automated | `StreamTimingIT`, `BackpressureTest` (includes `producerDoneWakesTheWaitingWriter`) | 3 of 3 and 7 of 7 pass |
| Capture 2026-11-13 | Packaged jar on the stub, production heartbeat 5 s; a 3-chunk stream with 400 ms chunk delay, and one the client leaves | Stream 1: `first_token_ms` 410, `provider_latency_ms` 1251, status `OK`. Stream 2: `PARTIAL_STREAM`, 3016 and 1508. Metrics `gateway_stream_first_token_seconds` and `gateway_stream_duration_seconds` labelled by model and outcome only |
| Defect found | First capture showed `provider_latency_ms` 6242 for a 1.2 s stream, repeatably | The writer waited out the 5 s heartbeat after the producer finished; `producerDone` now wakes it; BUGS #46 and #47 (the second: an `IOException` for a gone client logged at ERROR) |

**Why it was built this way.** Streaming users feel time to first token, not total time. It is measured on the monotonic clock
from provider send to the first content chunk, recorded once from the stream's single terminal, and kept on the ledger row so
it reconciles with the metric.

**Trade-offs and alternatives.** Labels are model and outcome only, so a tenant cannot be seen in the metric (cardinality,
NFR-09); the per-tenant view is the ledger. The integration tests use a 200 ms heartbeat, which hid the defect until a capture
with production settings.

**Not covered / limits.** Stub timings only; they show the meters and the column work and are not latency figures.

**Pending.** None.

## T32 Data-sensitivity routing (plan 13.2, ADR-20)

Commit `699f272`, CI 43401747676 success.

| Check | Setup | Result |
|---|---|---|
| Automated | `SensitivityRoutingIT` 9, `SensitivityRoutingTest` 8, `SensitivityClassifierTest` 13, `SensitivityCacheKeyTest` 2, `RestrictedNeverReachesPublicModelIT` 6 (release-blocking) | All pass (reports 2026-11-19) |
| Capture 2026-11-13 | Jar on the stub, routing `stub-echo,stub-echo-b,stub-private` (the first two cleared to INTERNAL, `stub-private` to RESTRICTED) | Plain text: `PUBLIC`, `stub-echo`. A card number: `RESTRICTED`, `stub-private`. An email: `INTERNAL`, `stub-echo` |
| Refuse rather than downgrade | Same card request while `stub-private` is made to fail before sending | 422 `SENSITIVITY_BLOCKED`, ledger `NOT_EXECUTED`; the same key retried with the model back is `OK` |
| No value stored | Search ledger and outbox for the test card digits | 0 matches in both; metric `gateway_invocations_total` carries a `sensitivity` label |

**Why it was built this way.** Masking alone still sends a request to a model that may be outside the approved boundary. The
level comes from the detectors that already run, each model declares the highest level it may receive, and the eligibility
filter applies to routing and to every failover candidate. The level is part of the cache key and `RESTRICTED` bypasses the
semantic cache.

**Trade-offs and alternatives.** Refusing costs availability for restricted traffic (it depends on the cleared models only),
accepted because failing over to a public model is a disclosure, not a recovery. Per-prompt minimum levels were not built;
tenant policy can raise the level, never lower it.

**Not covered / limits.** Classification is only as good as the pattern detectors. Free-form confidential text is `PUBLIC`
unless tenant policy raises it.

**Pending.** None.

## T33 Load test on the stub provider (plan 13.3)

Evidence: `docs/evidence/LOAD_TEST.md` and `docs/evidence/load-test/`. Gatling 3.16.0 against the compose stack, one gateway
on the stub, run once per mode, on an 11th Gen Intel i5-1135G7 laptop (4 cores, 8 logical, 23.7 GB) that also ran the load generator.

| Check | Setup | Result |
|---|---|---|
| Virtual threads on | 5 scenarios x 12 users, 90 s loops | 36003 requests, 0 failed, 305.11 req/s; all requests p50 106 ms, p95 430, p99 626, max 1269 |
| Virtual threads off | same | 32826 requests, 0 failed, 278.19 req/s; p50 142, p95 375, p99 489, max 1229 |
| Reconciliation | Gatling request count against ledger rows, per scenario | Equal in every scenario, both modes (36003 and 32826): no request lost between client and ledger |
| Findings | While building the test | New connection per request produced `Connection refused` from Docker Desktop's loopback proxy (not published); random UUIDs in prompts read as card numbers about one time in ten (BUGS #50) |

**Why it was built this way.** A latency claim is worth only what its measurement is: stated hardware, configuration, raw
reports, and a check that the count of requests equals the count of ledger rows.

**Trade-offs and alternatives.** One run per mode on a shared machine, so the on-versus-off difference is not significant (higher
throughput and tail latency with virtual threads in these two runs). CI compiles the simulation only (`perf-compile`),
because a shared runner's numbers mean nothing.

**Not covered / limits.** Stub provider, so no cost figure and no provider latency; not a saturation test (nothing failed); not
a capacity claim. Streaming figures are time to the last byte, not first token.

**Pending.** None; a run on production-like hardware is not planned.

## T34 Helm chart on kind (plan 13.4)

| Check | Setup | Result |
|---|---|---|
| Static checks | `helm lint`, `kubeconform` in CI | Green in CI (per README); chart in `deploy/helm/ai-gateway` |
| Rollout on kind | `docs/evidence/phase13/kind/`, kind v1.37 node, two replicas | Release ready after 28 s; securityContext `allowPrivilegeEscalation=false`, all capabilities dropped, read-only root filesystem |
| Rolling restart under load | One call at a time, each held 300 ms by the stub | Rollout complete after 58 s; 127 calls sent, 127 answered 200, 0 other; 127 ledger rows, all `OK` |
| NetworkPolicy | A caller without the client label | No connection (curl code 000). All four checks PASS |

**Why it was built this way.** The probes (liveness and readiness are separate, ADR-14), graceful drain of streams, a
disruption budget and egress limits are what a reference manifest has to show; running it on a real (local) cluster catches
what linting cannot.

**Trade-offs and alternatives.** kind is one node, so this is not an availability test. A reference chart, not an operated
deployment.

**Not covered / limits.** Not HA; no real ingress, autoscaling behaviour or provider traffic; stub only.

**Pending.** None.

## T35 Shared Redis rate limiter (plan 13.5, ADR-21)

Commit `2913d46`, CI 43418644887 success.

| Check | Setup | Result |
|---|---|---|
| Automated | `RedisTokenBucketLimiterIT` 3, `RateLimitIT` 3, `TenantRateLimiterTest` 7 | All pass |
| Shared across replicas | Three real replicas, shared mode, burst 10, 0.01/s, 30 requests round-robin | 10 answered 200 and 20 refused 429; fallback counter 0 on all three |
| Redis stopped | Cache Redis stopped, same load | Each replica falls back to its own bucket; 30 answered 200 and 6 refused 429 as printed (the two counts sum to 36, more than 30, so the probe's request count is **to be confirmed**); `gateway_ratelimit_fallback_total` 12 on each replica |
| Added latency | 400 sequential miss calls per mode, twice | Local p50 53.09 and 48.68 ms; shared p50 55.03 and 49.77 ms; p95 and p99 move both ways between runs, so the difference is not distinguishable from noise |

**Why it was built this way.** A per-replica limiter lets a tenant's rate grow with the replica count. A shared token bucket
(Lua on the cache Redis, the Redis clock) holds the rate regardless. The failure mode is decided in the ADR: the limiter fails
open to the local bucket, because rate limiting is capacity protection, unlike the budget, which fails closed (ADR-3).

**Trade-offs and alternatives.** Falling back means a tenant may get up to the limit per replica while Redis is down; the
fallback counter makes that visible. The shared mode is optional (`gateway.rate-limit.mode: SHARED`); local remains the default.

**Not covered / limits.** Three replicas on one machine; the latency figure is wall time of `curl` including connection setup.

**Pending.** None.

## T36 Advisory model grading (plan 14.1, ADR-22)

Commits `8bf83df` (CI 43429979147 success) and `2670535` (CI 43444853256 success on re-run; the first attempt failed on a
flaky `OutboxTransactionalIT`, whose racy assertion `4d7966d` removed).

| Check | Setup | Result |
|---|---|---|
| Automated | `JudgeScoringIT` 5, `JudgeIsolationTest` 2 (release-blocking: a judge score never changes a gate result) | All pass |
| End to end, stub judge | `docs/evidence/phase14/judge-e2e.txt`: register a prompt, 3-case dataset, evaluate with `judge:true` | 3 of 3 passed, `scorePct` 100.0, threshold 90.0, `promotionAllowed` true, judge grade shown beside the run |
| Live calibration | Real `gpt-4o-mini` judge, 8 hand-scored items (`judge-calibration-live.txt`) | 8 of 8 scored, coverage 1.0; agreement with the hand scores per criterion: exact 0.50, within one point 0.75; mean absolute error 1.00 (relevance) and 0.75 (faithfulness, format) |
| Cost | Ledger rows of the calibration tenant | 8 `OK` rows, USD 0.00028470 in total; the report header prints `judge-cost-usd=0`, a discrepancy **to be confirmed**; later reruns hit the exact cache (16 `CACHE_HIT_EXACT`, no provider call) or replayed |

**Why it was built this way.** A deterministic gate cannot see answer quality, so a model grade is shown next to it, but a judge
is nondeterministic, can be flattered by what it grades, and costs money per call, so it never gates promotion and runs through
the gateway like any call (ledger, budget, masking). Calibrating once against human scores says how far to trust it.

**Trade-offs and alternatives.** Exact agreement of 0.50 on 8 items is a small sample and says the grade is a hint, not a measure.
A second judge model or more human labels would improve it at more cost.

**Not covered / limits.** Eight items; one judge model; advisory only.

**Pending.** Larger calibration set, not scheduled.

## T37 Embedding retrieval harness and the threshold sweep (plan 14.2, ADR-23)

| Check | Setup | Result |
|---|---|---|
| Automated | `RetrievalHarnessTest` 5; `HnswSweepSmokeIT` 1 | All pass |
| Harness self-test | `phase14/retrieval-harness-selftest.txt` with two **stand-in** embedders (lexical, folded), 30 answerable and 20 unanswerable questions | The harness tells them apart: at threshold 0.50 correct hits 17 of 30 against 25 of 30, wrong hits 13 of 20 for both. Recall@1 1.0000 for both. This describes no real model |
| SageMaker plan | See T30 | Dry run only |

**Why it was built this way.** Before paying for a fine-tune, measure what the semantic cache would get wrong at each
similarity threshold with the current embedding model, then compare a candidate on the same fixed set (ADR-23).

**Trade-offs and alternatives.** Fine-tuning needs a real corpus the repository does not have; the harness is useful without
one because it also tells which threshold to choose.

**Not covered / limits.** No real before-and-after: the figures above come from stand-ins and are never quoted as a model result.

**Pending.** The fine-tune itself (no real corpus, no AWS credentials).

## T38 Q0 alignment and consumer-facing contract (2026-11-14 to 2026-11-15)

| Check | Setup | Result |
|---|---|---|
| Ledger behaviour for a consumer | `GatewayLedgerIT` (Q0.3, TDD 5.3 confirmation) | 7 of 7 pass; commit `cdddbac`, CI 43570478935 success |
| Flaky outbox test | `4d7966d` stops `OutboxTransactionalIT` asserting an unpublished row (the relay context is cached by `KafkaRelayIT`) | CI 43568872867 success |
| Docs aligned with code | `8f5b627`: no 202 or polling, RS256 only, single audience, no exactly-once wording | Documentation only |
| Consumer contract | `docs/integration/CONSUMER_CONTRACT.md`, JSON Schemas v1, `ConsumerContractIT` (8) | 8 of 8 pass; CI 43671142174 success |
| Service tokens | `ServiceTokenIT` (7), see T22 | 7 of 7 pass |

**Why it was built this way.** A sibling application consumes the gateway, so the response shape and the identity rules are a
contract; validating real responses against the schemas keeps the document and the code from drifting.

**Trade-offs and alternatives.** Schemas validated in an IT catch drift only for the paths the IT exercises.

**Not covered / limits.** The consumer-side tests live in the consumer's repository.

**Pending.** None.

## T40 Response evidence fields (D1.1.5) and the verify_guide re-run (PQ1.1.7)

Commits `de74e75` (CI 44294126736 success) and `db75e82` (CI 44300507908 success).

| Check | Setup | Result |
|---|---|---|
| Fields equal the ledger | `ResponseFieldsIT` (real Postgres, stub) | 5 of 5 pass: `dataSensitivity` on a 200 and on the stream's final event equals the row's; `firstTokenMs` only on the stream's final event and absent when no token was produced; a replay carries no level; `SENSITIVITY_BLOCKED` names the level, never the matched value |
| Hand-run guide | `private/scratch/verify_guide.sh` on the stub, 2026-11-18 | 64 passed, 0 failed |
| Playwright in CI | CI job `e2e`, 7 serial specs (golden path 4, sign-in 3) | 7 passed on 2026-11-18 (local stub, scripted IdP) |

**Why it was built this way.** A caller should see the sensitivity level and time to first token that the audit trail holds;
the test compares the response with the row so a rounded or drifting value fails. Fields are additive and optional, so the v1
contract does not break.

**Trade-offs and alternatives.** Returning the level lets a caller learn that its text matched a detector (not which value);
accepted because the caller sent the text. A new endpoint was not needed.

**Not covered / limits.** Stub timings only; no latency claim.

**Pending.** None.

## T41 Security auditor role and console sign-in (D1.2.3)

Commit `557762c`, CI 44328998991 success. Platform follow-up: T25 (GW-1).

| Check | Setup | Result |
|---|---|---|
| Auditor boundaries | `AuditorAccessIT` | 5 of 5 pass: reads ledger metadata, audit events and the review queue of its own tenant; chat, budgets, export, prompts and review decisions 403; other roles 403 on auditor reads; no token 401; another tenant's row 404; windows over 31 days or limits over 500 are 400 |
| Real identity provider | `ConsoleOidcLoginIT`, Keycloak 26.3 in Testcontainers, generated passwords | 3 of 3 pass (about 70 s, mostly Keycloak start-up): the auditor token is accepted for reads and refused for writes; operator and reviewer tokens refused on auditor reads; wrong verifier, missing challenge and unregistered redirect refused by Keycloak |
| Console side | `oidc.test.ts` (6 tests); `e2e/oidc-login.spec.ts` (3) against a scripted provider and a real gateway | Part of Vitest 18 of 18 and Playwright 7 passed |

**Why it was built this way.** The auditor is a role with a read-only endpoint set, not a flag on the operator, so an audit
reader cannot spend or change anything. The login test runs a real Keycloak and a gateway that trusts only its keys, so the
realm configuration is tested, not assumed.

**Trade-offs and alternatives.** Pasting a token (Phase 9) was simpler and is still possible; the PKCE login removes the
manual step at the cost of an identity provider dependency. The console client fixes `tenant_id` to `tenant-a`; per-user tenants need a realm user-profile change.

**Not covered / limits.** Sign-out drops the in-memory token and does not end the Keycloak session; the platform realm file is not edited here.

**Pending.** None.

## T42 Human review queue (D1.2.4)

Commit `557762c`, CI 44328998991 success.

| Check | Setup | Result |
|---|---|---|
| Queue and decisions | `ReviewQueueIT` (real Postgres) plus `ReviewPolicyTest` | `ReviewQueueIT` 5 of 5 pass: a flagged, blocked or `RESTRICTED` call gets a `review_item` in the ledger row's transaction; neither API nor table holds request text (the test searches both for the planted words); one decision per item (second is 409); a contradicting label is 422; the caller cannot review their own call (403 and a database CHECK); an auditor reads and gets 403 on a decision; a trigger refuses content edits and deletes |
| Audit | the decision | `REVIEW_DECIDED` audit row |

**Why it was built this way.** Human review without a new store of sensitive text: the queue points at the ledger and shows
why a call was queued, not what it said.

**Trade-offs and alternatives.** A reviewer cannot read the prompt text (only the template version by hash for registry
prompts), which limits what a reviewer can judge; the alternative would add a payload store.

**Not covered / limits.** Closed labels only, no free text; no workflow beyond the queue.

**Pending.** None.

## T43 Drift against a frozen baseline (D1.2.4)

Commit `557762c`, CI 44328998991 success (job `telemetry` runs the promtool rule tests).

| Check | Setup | Result |
|---|---|---|
| Frozen baseline holds | `EvalDriftIT` (stub, no key) | 3 of 3 pass: the frozen baseline scores 80.00 again (4 of 5), breached 0; the test baseline recording 100.00 breaches with `exact-label` newly failing and breached 1 |
| Unit checks | `DriftCheckTest`, `DriftBaselineFileTest`, `HarnessFixtureChecksumTest` | Pass (per-class counts to be confirmed) |
| Alert rules | promtool `GatewayEvalDrift`, `GatewayEvalDriftStale` (fires and stays quiet) | SUCCESS in CI `telemetry` |

**Why it was built this way.** The provider can change a model under the same name. A checksum-pinned baseline re-run through
the governed path (one ledger row per case) detects a regression as a case that passed and now fails or a score drop beyond a
threshold; a case that already failed in the baseline does not alert.

**Trade-offs and alternatives.** On the stub the baseline tests the pipeline, not a model; a real-model baseline would cost
money and was not made. Refreshing needs a new versioned file and a checksum entry, deliberately manual.

**Not covered / limits.** No real-model drift signal; baseline labels are hand-authored.

**Pending.** A real-model baseline (paid run, needs approval).

## T39 CI runs in the window (read from `gh run list`, 2026-11-19)

| Commit | Change | `ci` run | Result |
|---|---|---|---|
| `7f866ed` | Phase 11 | 43247368682 | success |
| `69b9f21` | 13.1 | 43339169945 | success |
| `699f272` | 13.2 to 13.4 | 43401747676 | success |
| `2913d46` | 13.5, 13.6 | 43418644887 | success |
| `e2da3d0` | tracker edit | 43421627674 | **failure** (docs-only commit; cause to be confirmed) |
| `8bf83df` | 14.1, 14.2 | 43429979147 | success |
| `2670535` | judge calibration | 43444853256 | success on re-run (attempt 1 failed, flaky outbox test) |
| `4d7966d`, `cdddbac` | Q0.7, Q0.3 | 43568872867, 43570478935 | success |
| `4c6b5c8`, `4a22b19` | contract, `exp` | 43671142174, 43708910928 | success |
| `4e05659` | security review | 44031494585 | success |
| `de74e75`, `db75e82`, `557762c` | D1.1.5, PQ1.1.7, D1.2.3 and D1.2.4 | 44294126736, 44300507908, 44328998991 | success |
| `05efc57` | PQ1.2.9 | 44420406768 | **failure** (cause to be confirmed; fixed by `300a310`) |
| `300a310` | PayloadLeakageIT fix | 44423904342 | success |
| `2694b5b` | D1.3.1 | 44439544776 | success |
| `86143aa` | PR #1 merge | 44443485636 | success |
| `a933e19` | license, AI use policy | 44445735392 | **failure** (job `e2e`, a failed download of the Maven distribution; to be confirmed) |
| `d7262f5` | PR #2 merge | 44446081406 | success |
| `25bb233` | source headers | none found | CI pending; Bedrock tool ITs (T20) uncommitted: CI run id pending push |

## Not covered by automated tests here

Live Bedrock figures, any Terraform `apply`, real SMTP delivery, live S3 export, any fine-tune. Each waits on credentials and
approval; the README and `PLATFORM_FACTS.md` section 7 say so.

# ai-gateway: feature testing guide

Scope: every built feature, the automated tests that hold it, how to run them, what a good run prints, how they fail,
and what to say about them in an interview. This is the test-centred guide. For hand-run `curl` walkthroughs with
captured responses, see [`docs/FEATURE_TESTING_GUIDE.md`](../FEATURE_TESTING_GUIDE.md) (the manual walkthrough).

Last full run: **2026-11-19**, `./mvnw -B -ntp verify`, BUILD SUCCESS, on one Windows laptop, stub provider, no key, no spend.

| Module | Unit (surefire) | Integration (failsafe) |
|---|---|---|
| gateway-core | 343 | none |
| gateway-adapters | 40 | 136 (3 skipped: need a key) |
| gateway-api | 97 | 246 |
| gateway-eval | 18 (1 skipped: live) | none |
| usage-aggregator | 16 | 16 |
| gateway-console (Vitest) | 18 | Playwright: 7 specs (golden path 4, SSO sign-in 3) |

Totals: 514 unit and 398 integration run, 4 skipped, 0 failed (D1.3.1 included). The `verify_guide.sh` re-run on the same day: 64 passed,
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
**Expected (2026-11-19).** All green on the stub. **Limits.** OpenAI and Bedrock tool calling are mapping tests on
recorded shapes only; never run live. No streaming of tool calls.
The end-to-end proof will be at `docs/proof/d1-3-1-tool-calling-e2e-2026-11-19.md`.

## Not covered by automated tests here

Live Bedrock figures, any Terraform `apply`, real SMTP delivery, live S3 export, any fine-tune. Each waits on credentials and
approval; the README and `PLATFORM_FACTS.md` section 7 say so.

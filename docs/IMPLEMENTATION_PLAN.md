# Implementation Plan

> Items marked **PROPOSED** (3.8, 10.8, 11.9–11.12, Phase 12, Phase 13, Phase 14) were planned additions; the per-item status below and in `PHASE_TRACKER.md` says which are built.

**Build status (2026-11-12):** Phases 0–10 are built, tested, committed, tagged (`phase1`–`phase10`) and pushed; CI result on GitHub not verified from this workstation (private repository, CLI not authenticated); confirm in the Actions tab. 10.8 is built against a mail-capture container (real SMTP not done). Phase 11 is built offline and committed (tag `phase11`) (no AWS apply, no live Bedrock, no real SMTP). Phase 12 is built in the separate `ops-agent` repository. Phase 13 (13.1–13.6) is built and committed. **Update 2026-11-13:** Phase 14 (14.1 advisory model grading, 14.2 embedding harness and fine-tune plan) is built against the stub and an offline plan, green, and committed (8bf83df); its live judge calibration ran the same day on a second go-ahead (8 calls, $0.00028470, guide §14.1). Any SageMaker job is blocked on a real corpus and AWS credentials. The
per-item record, with the real test names and every deviation from this plan, is `PHASE_TRACKER.md`.

Eleven phases. Every phase ends in something **runnable and demonstrable**, with the test that says
it is done. Git tags per phase.

**The phase gate is not calendar time.** A phase is done when the build is clean, its focused tests
pass, the demo runs, **one failure mode has been deliberately exercised**, and you can explain the
phase for three minutes without notes. At twelve hours a day with three AI assistants in the IDE,
code arrives far faster than understanding. This gate is the only thing preventing a second
impressive repository its author cannot defend.

```mermaid
gantt
    title Phase order (relative effort, not calendar days)
    dateFormat X
    axisFormat %s
    section Foundation
    P0 spike                      :0, 2
    P1 modules · stub · ledger    :2, 5
    P2 prompt registry · outbox   :7, 4
    section Core
    P3 real provider · cost       :11, 3
    P4 cache · budget · resilience:14, 6
    P5 masking · risk · privacy   :20, 3
    section Governance
    P6 evaluation gate            :23, 3
    P7 streaming lifecycle        :26, 3
    section Platform
    P8 kafka · aggregator         :29, 4
    P9 console                    :33, 3
    P10 observability · profiles  :36, 4
    section Proof
    P11 cloud · bedrock · consumer:40, 5
```

---

## Phase 0 — Day-0 spike (`phase0`)

| # | Increment | Done when |
|---|---|---|
| 0.1 | Four-module skeleton; ArchUnit proves core has no Spring, JPA, Redis or provider SDK | `ModuleBoundaryTest` |
| 0.2 | Both candidate providers callable; **both return usage metadata** | `ProviderSpikeIT` prints usage from each |
| 0.3 | Testcontainers Postgres + pgvector + Redis reachable | `InfraSpikeIT` |
| 0.4 | JWT validated (issuer, audience, expiry, skew, algorithm) → `TenantContext` | `SecuritySpikeIT` |
| 0.5 | `SELECT … FOR UPDATE` reservation proven correct under concurrency | `RowLockSpikeIT` |
| 0.6 | Redis projection write + deliberate failure path | `ProjectionSpikeIT` |
| 0.7 | `CLAUDE.md` invariants written **before any real code** | file exists, enforced at review |
| 0.8 | Container budget verified against the dev machine | suite runs without stalling the IDE |

**Stop conditions.** 0.2 failing for either provider means the ledger cannot be built as designed.
0.5 failing means budget correctness needs re-planning before Phase 4.

---

## Phase 1 — Modules, stub, ledger, idempotency (`phase1`)

Stub provider only. No spend, no external dependency, fast loop.

| # | Increment | Done when |
|---|---|---|
| 1.1 | Normalized contracts in core; ports defined | `ContractShapeTest` |
| 1.2 | `invocation_ledger` + V1 migration, monthly partitioning, future-partition job | `LedgerPersistenceIT`, `PartitionMaintenanceIT` |
| 1.3 | Stub adapter implementing the full port including `classify()` | `StubAdapterTest` |
| 1.4 | `POST /api/v1/chat` behind JWT + RBAC | `ChatEndpointIT` |
| 1.5 | Tenant-scoped repositories; cross-tenant → 404 | `TenantIsolationIT` **(blocking)** |
| 1.6 | `idempotency_record` with `IN_PROGRESS`/`COMPLETED`/`UNKNOWN_OUTCOME`; concurrent key → 409/202 | `IdempotencyRaceIT` **(blocking)** |
| 1.7 | Ledger row on every terminal status | `LedgerCompletenessTest` **(blocking)** |
| 1.8 | One error shape; liveness and readiness **separate** | `ErrorShapeTest`, `ProbeSeparationTest` |

> **Demo:** a governed call, a ledger row, and two concurrent requests with the same key producing
> one execution. **Failure exercised:** stub throws — the error path still writes a ledger row.

---

## Phase 2 — Prompt registry, template safety, outbox (`phase2`)

Before any real provider, so prompt identity is on the ledger from the first paid call.

| # | Increment | Done when |
|---|---|---|
| 2.1 | `prompt_template` + V2; immutable versions, checksum over resolved identity | `PromptImmutabilityIT` |
| 2.2 | Partial unique index — one `ACTIVE` per tenant per prompt | `PromptUniquenessIT` |
| 2.3 | **Template safety**: variable schema validation, no expression evaluation, deterministic rendering, restricted system-message capability | `TemplateSafetyTest` **(blocking)** |
| 2.4 | Register / list / diff endpoints, `PROMPT_OWNER` role | `PromptRegistryIT` |
| 2.5 | Promotion in one transaction: row lock, checksum verify, audit event | `PromotionTransactionIT` |
| 2.6 | `outbox_event` written in the ledger transaction | `OutboxTransactionalIT` |
| 2.7 | Ledger carries prompt id, version and checksum | `LedgerCompletenessTest` extended |

> **Demo:** promote v2 against the stub while running, see the new version and checksum on ledger
> rows, roll back, see the original. **Failure exercised:** concurrent promotions — one wins, one
> aborts cleanly.

---

## Phase 3 — First real provider and cost (`phase3`)

| # | Increment | Done when |
|---|---|---|
| 3.1 | Provider A adapter; contract test suite established | `ProviderAContractIT` |
| 3.2 | `model_descriptor` catalogue + `price_entry` with pricing version and region | `CatalogueTest` |
| 3.3 | Cost engine — `BigDecimal`, input/output/cached tokens priced separately | `CostArithmeticTest`; ArchUnit bans `double` |
| 3.4 | `UsageSource` — provider-reported vs `ESTIMATED`, provenance retained | `UsageProvenanceTest` |
| 3.5 | Failure classification with `ExecutionCertainty` | `FailureClassificationTest` |
| 3.6 | Post-send timeout → `UNKNOWN_OUTCOME`, **never retried** | `UnknownOutcomeIT` **(blocking)** |
| 3.7 | CI path that runs without provider secrets | green CI with no keys configured |
| 3.8 | **PROPOSED** Live-model evaluation run: fixed question set against the real provider, a hand-scored sample, every figure taken from this repository's ledger | `LiveRunReport` committed; `openai`-tagged, excluded from default CI; key read from the environment only |

> **Demo:** a real call with real cost attribution and pricing provenance. Force a post-send timeout
> through a proxy; show one charge, not two.

---

## Phase 4 — Cache, budget, resilience (`phase4`)

The heaviest phase and the strongest demo in the project.

| # | Increment | Done when |
|---|---|---|
| 4.1 | Cache-key canonicalisation covering every identity field | `CacheKeyCompletenessTest`, property-based **(blocking)** |
| 4.2 | Caffeine L1, Redis L2, fail **open** → `CACHE_DEGRADED` | `L1CacheIT`, `CacheFailOpenIT` |
| 4.3 | Cache tier controls: TTL, encryption at rest, per-tenant purge, backup exclusion | `CacheControlsIT` |
| 4.4 | `budget_window_usage` + `budget_reservation` + V3; availability = limit − settled − active | `BudgetArithmeticTest` |
| 4.5 | Reservation sequence: `FOR UPDATE` → commit → **synchronous Redis projection** | `ReservationSequenceIT` **(blocking)** |
| 4.6 | Projection failure → `GOVERNANCE_UNAVAILABLE`, **no provider call** | `ProjectionFailureIT` **(blocking)** |
| 4.7 | Settlement, release, `UNKNOWN_OUTCOME` hold; reconciler resolves stranded reservations | `ReconciliationIT` **(blocking)** |
| 4.8 | Eligibility before cache, reservation after the miss | `ReservationOrderingTest` |
| 4.9 | Breaker per provider-model, bulkhead, explicit queue limits, timeout budgets, pool ceilings, per-tenant concurrency cap, overload response | `ConcurrencyIsolationIT`, `OverloadResponseTest` |
| 4.10 | Semantic cache: opt-in, encrypted, minimised, prohibited classes enforced in code, tenant filter inside the pgvector query | `SemanticCacheIT`, `SemanticCacheProhibitionTest`, `VectorTenantIsolationTest` **(blocking)** |
| 4.11 | **HNSW sweep** — `m`, `ef_construction`, `ef_search` vs recall and p95 | `HnswRecallEvalIT` produces the published table |

> **Demo:** exhaust a quota and get a denial with a reset time; kill Redis and watch
> `GOVERNANCE_UNAVAILABLE` rather than ungoverned traffic; kill the app mid-call and watch the
> reconciler resolve the stranded reservation; show a zero-cost cache hit that took no reservation.

This is the phase that demonstrates a control which is correct **under failure** — a materially
different claim from one that works on the happy path.

---

## Phase 5 — Masking, risk policy, privacy (`phase5`)

| # | Increment | Done when |
|---|---|---|
| 5.1 | Pattern detectors and masking, **named as detection, not DLP** | `PatternDetectorTest`, false-positive/negative corpus |
| 5.2 | `security_audit` — type, count, risk score, action; never the value | `SecurityAuditIT` |
| 5.3 | Injection classification → allow / annotate / block per tenant policy | `RiskPolicyTest` |
| 5.4 | **No prompt or response in logs, traces or events** | `PayloadLeakageTest` **(blocking)** |
| 5.5 | Debug capture gated: synthetic data, feature flag, encryption, retention, access audit, **startup failure outside approved environments** | `CaptureGuardTest` **(blocking)** |
| 5.6 | Egress controls: fixed base URLs, DNS/IP allow-list, TLS hostname validation, request-size limits | `EgressControlIT` |
| 5.7 | Per-tenant rate limiting, independent of budget | `RateLimitIT` |

> **Demo:** a prompt with synthetic identifiers — masked in the provider request, recorded as
> type-and-count, absent from every log line, span and event.

---

## Phase 6 — Evaluation gate (`phase6`)

| # | Increment | Done when |
|---|---|---|
| 6.1 | `eval_case` / `eval_run` + V4; versioned datasets | `EvalPersistenceIT` |
| 6.2 | Deterministic property evaluators; pinned settings; explicit nondeterminism policy | `AssertionEvaluatorTest` |
| 6.3 | Weighted scoring against threshold; run stored as promotion evidence | `EvalRunnerIT` |
| 6.4 | Promotion verifies the referenced run **and** the candidate checksum | `EvalGateIT` **(blocking)** |
| 6.5 | `gateway-eval` runs as its own CI job | green job on `main` |
| 6.6 | README states what evaluation does **not** cover, and names the future phase (frozen baseline-vs-candidate, drift handling, human review for high-risk prompts) | text reviewed |

> **Demo:** a deliberately degraded candidate is refused promotion with the failing cases listed.

---

## Phase 7 — Streaming lifecycle (`phase7`)

| # | Increment | Done when |
|---|---|---|
| 7.1 | SSE endpoint with lifecycle events | `StreamingIT` |
| 7.2 | `PARTIAL_STREAM` state persisted | `StreamLifecycleTest` |
| 7.3 | Client disconnect → settlement from reported usage | `DisconnectSettlementIT` **(blocking)** |
| 7.4 | No usage reported → `ESTIMATED` retained until reconciliation | `EstimatedUsageIT` |
| 7.5 | Cancellation propagated where supported; bounded buffer; overrun terminates rather than grows heap | `CancellationTest`, `BackpressureTest` |

> **Demo:** disconnect mid-stream; spend is still accounted for correctly and labelled honestly.
>
> **Built as:** the plan's `CancellationTest` and `BackpressureTest` are, respectively, `CancellationTest` (provider-facing, in
> `gateway-api`) and `BackpressureTest` (the bounded buffer, in `gateway-core`) plus the overrun cases in `StreamRunnerTest`. "Retained
> until reconciliation" in 7.4 became "the label stays": there is no provider billing feed to reconcile against. See `PHASE_TRACKER.md`.

---

## Phase 8 — Kafka and aggregator (`phase8`) — built; deviations in `PHASE_TRACKER.md`

Outbox already exists from Phase 2 and SQL rollups already work. Kafka is added deliberately.

| # | Increment | Done when |
|---|---|---|
| 8.1 | Relay with `SKIP LOCKED`; **durable publish marker** before retention deletes | `OutboxRelayIT`, `OutboxRetentionTest` |
| 8.2 | SQL rollups over the ledger (useful without Kafka) | `SqlRollupIT` |
| 8.3 | `gateway.calls` contract — identifiers and numbers only | `EventPayloadPrivacyTest` **(blocking)** |
| 8.4 | `usage-aggregator` as the second deployable; idempotent by event id | `RollupIT`, `DuplicateDeliveryIT` (Postgres-backed: the primary key is the guarantee) |
| 8.5 | Schema compatibility rules, poison-event policy, DLQ with replay approval, named alert ownership | `DlqIT`, documented in `EVENTS.md` |
| 8.6 | Aggregator outage → serving unaffected, rollups catch up | `AggregatorOutageIT` |

> **Demo:** run traffic, stop the aggregator, replay duplicates deliberately, restart — rollups
> reconcile with no double counting.

---

## Phase 9 — Console (`phase9`) — built; deviations in `PHASE_TRACKER.md`

| # | Increment | Done when |
|---|---|---|
| 9.1 | Auth, API client, error handling | manual walkthrough |
| 9.2 | Usage and cost views from rollups | charts render from real data |
| 9.3 | Budget administration and prompt lifecycle **through the protected API**, same RBAC, same audit | round-trip persists with an audit row |
| 9.4 | Ledger explorer with status filters and query-time bounds | blocked, cached and unknown outcomes visible |
| 9.5 | Best-effort live feed; **ledger authoritative after reconnect** | `ConsoleReconnectIT` |
| 9.6 | Playwright e2e over the golden path | `e2e/golden-path.spec.ts` |

> **Demo:** drive the whole governance story from the browser; disconnect and reconnect, and show
> the feed reconciling against the ledger rather than claiming its own truth.

---

## Phase 10 — Observability and profiles (`phase10`)

| # | Increment | Done when |
|---|---|---|
| 10.1 | Metrics with **bounded labels** — provider, model, status, task class only | `MetricCardinalityTest` **(blocking)** |
| 10.2 | OTel spans, `gen_ai.*` attributes, redacted correlation ids, capture off by default | trace visible end to end |
| 10.3 | ECS JSON logs, identifiers only | `LogFormatTest` |
| 10.4 | Dashboards: budget denials, failover safety, unknown outcomes, cache state, error rate, latency, reconciliation lag, outbox lag | panels populate after the demo script |
| 10.5 | Alert rules with named ownership | rules fire in forced scenarios |
| 10.6 | Compose profiles finalised; fault and readiness demonstrations scripted | `demo/run_faults.sh` exits 0 |
| 10.7 | Exported trace and dashboard screenshots committed | files in `docs/evidence/` |
| 10.8 | **PROPOSED** Alert delivery: Alertmanager routes the 10.5 rules to email. Local profile uses a mail-capture container, not a real SMTP server | forced scenario yields one captured email per rule; real SMTP checked last (see credential order) |

---

## Phase 11 — Cloud, Bedrock, real consumer (`phase11`)

| # | Increment | Done when |
|---|---|---|
| 11.1 | **Bedrock compatibility spike.** Success = adapter + capability/pricing metadata + passing contract tests, nothing else | `BedrockContractIT`; **any leak documented under ADR-15, not refactored away silently** |
| 11.2 | Distroless non-root image, probes, graceful shutdown, signed image and provenance | image builds, probes respond |
| 11.3 | ECS Fargate + ALB, desired count 2 | public endpoint serves a governed call |
| 11.4 | RDS Postgres + pgvector, ElastiCache Redis | migrations apply; **tested restore** |
| 11.5 | Secrets Manager, task role, no static credentials, documented rotation | no key material in image or task definition |
| 11.6 | CloudWatch alarms: budget denial rate, provider error rate, reconciliation lag, outbox lag | alarms fire in forced scenarios |
| 11.7 | Teardown and rebuild from IaC | environment destroyed and recreated |
| 11.8 | **Sibling project routed through the gateway** | its golden path passes through; gateway ledger shows its calls with cost attribution |
| 11.9 | **PROPOSED** Cross-provider comparison: the same `gateway-eval` question set through OpenAI and Bedrock; table of deterministic property pass rate, measured latency and measured cost | table in `docs/evidence/`; every figure from the ledger; no "quality" claim |
| 11.10 | **PROPOSED** Terraform for the 11.3–11.6 resources; GitHub Actions authenticates to AWS through OIDC, no stored keys | `terraform validate` and offline plan green; `apply` only with explicit approval |
| 11.11 | **PROPOSED** Deploy, record, destroy: capture evidence, then `terraform destroy` | teardown evidence alongside 11.7 |
| 11.12 | **PROPOSED** Ledger metadata export to object storage (ADR-19): checksums and bounded metadata only, tenant-prefixed keys, read-only over the append-only ledger | `ExportIT` on MinIO; `ExportTenantIsolationIT` cross-tenant negative **(blocking)**; no text fields |

> **Demo:** the sibling reconciliation copilot runs an investigation end to end; every model call
> appears in the gateway ledger, while the copilot's own three advisors remain exactly as designed.

11.8 is the payoff artifact: two services, one platform boundary, and a coherent account of which
concerns live on each side of it.

---

## Phase 12 — Incident-triage agent, separate repository (`ops-agent`, PROPOSED)

Not a gateway module and not part of the Maven reactor (ADR-18). Starts only after Phase 10 has
produced metrics, alert rules and a runbook. The gateway's only obligations are the surfaces it
already exposes: Prometheus metrics, health and readiness, identifier-only logs, and acting as a
normal consumer if the agent routes non-tool calls through it.

| # | Increment | Done when |
|---|---|---|
| 12.1 | Alertmanager webhook receiver; alert payload validated | contract test with recorded alert fixtures |
| 12.2 | Read-only tools: `queryPrometheus`, `searchLogs`, `readRunbook`, `checkHealth`; no write or restart tool exists | tool-registry test asserts read-only |
| 12.3 | Guardrails: step limit, token limit, per-run timeout; every tool call audited (tool, argument shape, result size, caller; no payload text) | `GuardrailIT`; audit row per call |
| 12.4 | Email with what fired, findings, likely cause, runbook steps, evidence links | captured-email test using the 10.8 mail container |
| 12.5 | Tests run against a stub model and fixture Prometheus/log servers; live run with a real key last | green CI with no keys |

> **Demo:** force a provider-error alert in the gateway; the agent investigates and an email arrives
> with findings. The agent never restarts or changes anything.

---

## Phase 13 — Interview-impact hardening (`phase13`, PROPOSED)

Chosen for impact on Java AI engineer interviews against cost. No cloud spend and no paid API: every item
runs on the stub provider and local containers. Bedrock and AWS stay in Phase 11, and the cross-provider
comparison stays at 11.9.

**Implementation order (owner decision, 2026-11-12).** Phase 13 starts only after the in-progress work closes:
Phase 10 committed and tagged, then Phase 11 (in progress: Bedrock adapter, ledger export, image and infra
workflows) built green, committed and tagged. Credential-gated steps (10.8 real SMTP, Phase 11 `apply` and live
AWS calls) wait for the owner's go-ahead and do not block. Then strictly
13.1 → 13.2 → 13.3 → 13.4 → 13.5 → 13.6, each green with its tests and its `FEATURE_TESTING_GUIDE.md` capture before
the next begins. 13.2 starts with ADR-20 and its test list reviewed before any code; 13.5 starts with ADR-21.
Design detail: TDD §15.8–15.13, ADR-20 and ADR-21 in `SYSTEM_DESIGN.md`, BRD FR-19 to FR-23. Model-graded ("LLM-as-judge") scoring was considered here and not
scheduled: it needs a paid API and must never gate promotion. It was later scheduled as 14.1, advisory only, built
against the stub.

| # | Increment | Done when |
|---|---|---|
| 13.1 | **Stream timing: time to first token and stream duration.** In the `/chat/stream` path, take a monotonic `System.nanoTime()` at provider send, at the first content chunk received from the provider, and at the terminal. Record `gateway.stream.first_token` and `gateway.stream.duration` as Micrometer timers through `InvocationMetrics`, with the same fixed SLO buckets. Labels: `model` (catalogue id) and `outcome` (`InvocationStatus` name) only. Recorded once, from the same terminal that writes the ledger row; a stream that never produced a token records duration only. Add `first_token_ms` (nullable integer) to the ledger row through a Flyway migration (new partitions inherit it); the ledger stays append-only. Add a Grafana panel (p50/p95 by model) and an OTel span event `first_token` carrying no attributes beyond the timing. No figure is published until measured (13.3) | `StreamTimingIT` (stub provider with a configured delay before the first chunk: timer count 1, value ≥ delay; disconnect before the first token: no first-token sample, one duration sample, one ledger row); `MetricCardinalityTest` covers both meters; `TracePrivacyIT` still green |
| 13.2 | **Routing by data sensitivity (ADR-20).** In `gateway-core`: `enum DataSensitivity { PUBLIC, INTERNAL, RESTRICTED }` and a pure `SensitivityClassifier` that maps the Phase 5 `PatternDetector` result (detector types and counts, never values) plus tenant policy to a level (for example card number or national id → `RESTRICTED`; email → `INTERNAL`). The catalogue gains `max_sensitivity` per model (Flyway migration, default `INTERNAL`); the stub gets a second "private" profile declaring `RESTRICTED`. `ModelRouter` filters eligibility by `model.max_sensitivity >= request.sensitivity` **before** any other ranking, and the same filter applies to every failover candidate. Exact and semantic cache keys include the level, and `RESTRICTED` bypasses the semantic cache. When no model is eligible, the request ends with a new status `SENSITIVITY_BLOCKED` (row in `FLOWS.md` §10, case in `LedgerCompletenessTest`, typed error, HTTP 422) and no reservation is taken. The ledger records the level only. Tenant policy can raise the level, never lower it below the detector result. Honest-scope line: classification is only as good as the pattern detectors, and free-form confidential text is classed `PUBLIC` | `SensitivityClassifierTest` (core, table-driven); `SensitivityRoutingIT`; **`RestrictedNeverReachesPublicModelIT` (release-blocking)**: a `RESTRICTED` request whose private model has its breaker forced open is not failed over to a public model, writes a `SENSITIVITY_BLOCKED` row, and makes zero sends on the public stub; a cache-key test proves a `PUBLIC` entry is never served to a `RESTRICTED` request; ArchUnit still green |
| 13.3 | **Measured load test.** Gatling (Java DSL, Maven plugin under a `perf` profile, not a deployable) against the compose stack with the stub provider at a fixed latency. Scenarios: exact cache hit, stub miss, budget block, sensitivity block, streaming. Ramp to a stated concurrency; record p50/p95/p99 and error rate from Gatling **and** reconcile the request count with ledger row counts for the run window. Run once with virtual threads on and once off (`spring.threads.virtual.enabled`) to give a measured answer to the MVC-versus-WebFlux question. State the hardware, JVM, image digests and settings in the report | `docs/evidence/LOAD_TEST.md` with the raw Gatling report; ledger rows equal accepted requests for the window; every figure from this run; no cost figure (stub) |
| 13.4 | **Kubernetes reference manifests.** Helm chart under `deploy/helm/ai-gateway`: a Deployment (non-root, read-only root filesystem, resource requests and limits), liveness and readiness on the existing separate probes, `preStop` and termination grace aligned with stream draining, an HPA on CPU, a PodDisruptionBudget, and a NetworkPolicy allowing egress only to Postgres, Redis, Kafka and the provider allow-list. Secrets come through `secretKeyRef`, with no values in the chart. Postgres, Redis and Kafka are external values. Verified on `kind` locally | `helm lint` and `kubeconform` green in CI; on `kind`, pods become ready, a governed stub call through a port-forward writes one ledger row, and a rolling restart drops no completed call; the README says "reference manifests, verified on kind", not HA |
| 13.5 | **Shared rate limiter (option), built.** A `RateLimiterPort` in core; the existing per-replica token bucket stays the default. A Redis Lua token-bucket adapter keyed by tenant is selectable per deployment. Its failure mode is decided in an ADR before any code (proposal: fall back to the local bucket, because rate limiting is protection, not money). Measure the added latency with 13.3 | `SharedRateLimitIT` with 3 gateway instances on one Redis keeps a tenant's total within its limit; with Redis stopped, the documented fallback is observed; the measured latency difference is in `LOAD_TEST.md`; the honest-scope row for rate limiting is updated |
| 13.6 | **README restructure for reviewers, built.** A ten-line summary at the top, then a "Design decisions to ask me about" list (post-send timeout never retried; recoverable dual write; one ledger row per terminal; cross-tenant 404; sensitivity routing; semantic cache opt-in with its measured reason), each linking to its ADR and test. The long status text moves to `PHASE_TRACKER.md` | a reviewer can find each decision, its ADR and its test from the first screen; the banned-phrases check passes |

> **Demo:** send the same prompt with and without a card number. The first goes to the public stub model;
> the second goes only to the private profile. Force the private model's breaker open, and the second is
> refused with `SENSITIVITY_BLOCKED`, never sent elsewhere. Grafana shows time to first token per model.

**Interview claim after Phase 13:** "Requests carrying detected restricted identifiers are routed only to
models declared for that level, including on failover, and are refused rather than downgraded. Latency
figures come from a stated load test reconciled with the ledger."

---

## Phase 14 — Advisory model grading and an embedding harness (`phase14`, PROPOSED; built against mocks)

Added on the owner's go-ahead (2026-11-13), after Phase 13. Mock first: everything below runs on the stub provider,
local containers and an offline Terraform plan. The live judge calibration then ran on a separate go-ahead
(2026-11-13: 8 paid calls, $0.00028470, guide §14.1 and `docs/evidence/phase14/judge-calibration-live.txt`). **Not
done**: any SageMaker job (AWS spend, credentials this workstation does not have, and a real corpus that this
repository does not have). Design: ADR-22 and ADR-23 in `SYSTEM_DESIGN.md`,
TDD §15.14–15.15, BRD FR-24 and FR-25.

| # | Increment | Done when |
|---|---|---|
| 14.1 | **Model-graded scoring (LLM-as-judge), advisory only (ADR-22).** Core `eval.judge`: a versioned `Rubric` (integer 1–5 per criterion, weighted), `JudgePort`, a strict `JudgeReplyParser` (one `SCORES k=n ...` line or not scored, never guessed), `JudgeScoring` (unscored cases counted, not averaged in as zero; truncated like the deterministic score). `POST .../evaluate` takes `"judge": true`, refused with `JUDGE_DISABLED` (422) unless `gateway.eval.judge.enabled` (off by default). The deterministic run is scored and stored first; then each case's first answer is graded through `InvocationService` as the same tenant (so each judge call is masked, screened, budget-checked and has its own ledger row and cost, key `judge-<run>-<case>`). The result goes to the new insert-only table `eval_judge_score` (V12) with integer scores, reason codes and the summed ledger cost, never text. Promotion never reads it. `gateway-eval` gets `JudgeCalibration` (exact agreement, within one, mean absolute error, coverage against a hand-scored synthetic sample) and `GatewayChatJudge` for the live run through a gateway | `JudgeScoringTest` (core, 9); `JudgeScoringIT` (5) including the **release-blocking** pair: a passing run with the lowest judge score promotes, a failing run with the highest judge score is refused; `JudgeIsolationTest` (**release-blocking**: no promotion source names the judge; judge off refuses before any call); `JudgeCalibrationTest` (5 scripted, 1 live skipped without a gateway); a real end-to-end capture on a local gateway |
| 14.2 | **Embedding fine-tune: harness and plan only (ADR-23).** `gateway-eval` `RetrievalHarness`: recall@1, recall@3 and MRR of paraphrases against canonical questions, and a threshold sweep that counts correct cache hits and **wrong answers served** by distractors, choosing the lowest threshold with zero wrong answers; it reports at the configured threshold (0.95) and the chosen one. A fixed, pinned synthetic question set (10 groups: canonical, 3 paraphrases, 2 distractors). Terraform `sagemaker_finetune.tf` (bucket and least-privilege role, created only with `enable_embedding_finetune=true`, default off), a training-job template and `train.py` (contrastive fine-tune of an open model), `scripts/sagemaker_finetune.sh` (dry run unless `CONFIRM_SPEND=yes`) and `scripts/embedding_eval.sh` | `RetrievalHarnessTest` (5: an oracle scores perfectly, a constant embedder is caught serving wrong answers, two stand-ins are told apart and the report is written); `HarnessFixtureChecksumTest`; `terraform validate`, offline plan 64 resources with the flag off and 70 with it on; the README line says "harness only" |

**Interview claim after Phase 14:** "Model grading exists, is advisory and is unreachable from promotion by a
release-blocking test; every judge call is a governed, ledgered call. For embeddings I built the measurement
before the training: a fine-tune is only worth running with a real corpus, and the harness says whether it helped
by counting wrong answers a semantic cache would serve."

---

## Credential order for all PROPOSED items

Build and test everything against mocks first: stub provider, recorded Converse responses, MinIO,
mail-capture container, fixture Prometheus and log servers, `terraform validate`. Real credentials
are used last, in this order, each only with explicit go-ahead: (1) OpenAI key from `.env` for
3.8 and the 12.5 live run; (2) SMTP credentials for real email; (3) AWS credentials and OIDC role
for Bedrock, S3 and deployment. Keys live in the environment or a secrets manager, never in the
repository, logs or chat.

---
## Sequencing against the sibling project

Alternate within the day — the sibling project's compile-and-green work is high-variance and
frustrating; this is greenfield and satisfying.

**Hard rule: the sibling project's green CI badge ships before this project's Phase 5.** A green
flagship remains the most valuable artifact in the portfolio; a second design document does not
substitute for it.

## Interview-readiness checkpoints

| After | Honest claim |
|---|---|
| Phase 2 | Immutable, gated prompt lifecycle with transactional evidence |
| Phase 3 | Governed model access with cost provenance and safe failure classification |
| Phase 4 | Budget control correct **under infrastructure failure**, plus measured retrieval tuning |
| Phase 7 | Streaming with correct usage accounting under disconnect |
| Phase 10 | An observable control plane with traces, dashboards and alerts |
| Phase 11 | A deployed platform with a real consumer routed through it |

## Claim discipline

No cost or latency figure until measured here, from these ledger rows, on stated hardware. Three
local replicas prove statelessness, not availability. The cloud deployment is a reference
deployment, not HA. Evaluation is deterministic property checking. Masking is pattern detection.
Kafka delivery is at-least-once. Dual-write is recoverable, not atomic. Each of these is a sentence
you should be able to say out loud without flinching.

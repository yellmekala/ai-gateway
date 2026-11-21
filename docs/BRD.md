# Business Requirements Document
## AI Gateway — Enterprise LLM Governance Control Plane

| Field | Value |
|---|---|
| Document | BRD — version 3 (canonical), revision 2026-11-19 |
| Supersedes | All earlier BRD drafts and `AI_GATEWAY_PROJECT_BRIEF.md` §3 |
| Companion docs | `TDD.md`, `ARCHITECTURE.md`, `IMPLEMENTATION_PLAN.md`, `SYSTEM_DESIGN.md` |
| Status | Design baseline, written before implementation. Built so far (see `PHASE_TRACKER.md`): Phases 0–13 committed (Phase 11 offline; Phase 12 in the `ops-agent` repository); Phase 14 committed (`8bf83df` and `2670535`, both CI green; `2670535` passed only on re-run, see the flaky outbox test in `PHASE_TRACKER.md`) (2026-11-14) |
| Revision | 2026-11-19: FR-26 to FR-31 (tool calling, Bedrock tool calling with a capability gate, response evidence fields, security auditor and console sign-in, review queue, drift), NFR-13 (licence and provenance), four risk rows and release-acceptance step 9 added; scope row for tool execution amended by ADR-24. FR-27 is built against a fake endpoint and its live AWS run is **pending**. |
| Data classification | Synthetic data only. No client names, hostnames or internal identifiers anywhere in this repository. |

**What this is.** A Java-native AI control plane with deliberate boundaries, measurable governance,
and documented limits. It is not a domain RAG platform, not an agent runtime, and not a data-loss-
prevention product. The engineering claim it makes is narrow and defensible: deterministic policy
execution, bounded failure behaviour, auditable cost control, and provider portability.

---

## 1. Problem Statement

An enterprise adopting generative AI across more than one application reaches the same four failures
in the same order:

1. **Credential sprawl.** Every application holds provider keys. Rotation is a cross-team exercise; revocation is a guess.
2. **Invisible cost.** Spend is known per provider invoice, not per tenant, team, feature or prompt version.
3. **Inconsistent controls.** Each team implements masking and screening differently. The organisation's posture is the weakest of them.
4. **Unmanaged prompt change.** Prompts live in source, ship as deploys, cannot be rolled back independently, and reach production with no evidence that output quality held.

In regulated settings each is an audit finding. "Who sent what to which model, under which prompt
version, at what cost, and what was masked before it left the perimeter?" must be answerable from
one system of record.

## 2. Business Goals

| Goal | Measurable outcome | Explicit non-goal |
|---|---|---|
| Governed model access | Every invocation carries tenant, policy, prompt version, model, outcome and usage evidence | Replacing the consuming application's business policy |
| Cost control | No concurrent request bypasses configured token or monetary budgets | Provider invoice reconciliation without a billing export |
| Provider resilience | Routing selects an eligible model and fails over **only** where execution is known safe to retry | A guarantee of exactly one provider request when a timeout lands after the request was sent (the outcome is recorded as unknown, never retried) |
| Prompt delivery discipline | Only evaluated, immutable prompt content is eligible for promotion | A general-purpose LLM quality platform |
| Portfolio credibility | Every phase has tests, a runnable demo, and explainable failure modes | Running a production topology on one laptop |

## 3. Scope

| Gateway owns | Consumer owns | Excluded from first release |
|---|---|---|
| Provider adapters, capability-based routing, tenant enforcement, budgets, caches, prompt registry, ledger, outbox, operational telemetry | Retrieval, documents, business workflow, authorisation beyond gateway RBAC, domain state, human approval | Tool execution (since ADR-24 the gateway forwards a caller's tools and returns tool calls but runs none), arbitrary URL fetch, agent planning inside the gateway (an external consumer may run agents, ADR-18), full DLP, invoice reconciliation, multi-region DR |

**The boundary rule.** The gateway knows cost, content shape and routing. It never knows business
meaning. Any requirement that would make it understand what a request *means* is rejected on
principle — that is the difference between a platform and a distributed monolith.

## 4. Stakeholders

| Stakeholder | Interest |
|---|---|
| Application teams | Ship AI features without owning credentials or guardrails |
| Platform / FinOps | Attribute and cap spend per tenant |
| Security & Compliance | Prove what left the perimeter and what was masked first |
| Prompt owners | Change prompts safely without a code deploy |
| SRE | Operate, observe and degrade it predictably |

## 5. Functional Requirements
> FR-12 to FR-16 and FR-19 to FR-25 were **PROPOSED**: planned additions placed in Phases 3, 10, 11, 12, 13 and 14 of `IMPLEMENTATION_PLAN.md`. Each row says whether it is built. FR-12 was run with the owner's go-ahead (`LIVE_RUN_REPORT.md`).
> **Built status (2026-11-19):** FR-26 to FR-31 are built (FR-27 against a fake endpoint; live AWS pending). FR-01 to FR-11 are built (Phases 1–10; see `PHASE_TRACKER.md`). FR-10's metrics, traces, dashboards and alert rules are built in Phase 10. FR-13 is built in Phase 10 against a local mail-capture container; delivery through a real SMTP server is not done. FR-17 and FR-18 are built in Phase 9.

| ID | Requirement | Acceptance criterion |
|---|---|---|
| FR-01 | Authenticated, tenant-scoped completion | Tenant derives only from validated JWT claims. A caller cannot select another tenant through any header, body field, path variable or query parameter. |
| FR-02 | Capability-based routing | Route only to models satisfying capability, residency, policy, context-limit and availability constraints. Callers declare capabilities, never a provider or model. |
| FR-03 | Safe retry and failover | Retry or fail over **only** for `NOT_SENT` or explicitly classified `RETRYABLE_FAILURE`. **Never** for `UNKNOWN_OUTCOME` or `PARTIAL_STREAM`. Record the classification on every failure. |
| FR-04 | Budget reservation and settlement | Authoritative reservation in the relational store; settle with provider-reported usage; release proven non-execution; expire and reconcile stranded reservations. Available = limit − settled − active reservations. |
| FR-05 | Ledger and outbox | Persist a minimised, immutable invocation record and its outbox event in the same database transaction. |
| FR-06 | Prompt lifecycle | Versions immutable by checksum. Promotion locks the active pointer and requires a passing evaluation run referencing that exact checksum. |
| FR-07 | Cache controls | Exact cache tenant-isolated and policy-versioned. Semantic cache opt-in, off by default, prohibited for regulated or action-taking task classes. |
| FR-08 | Security screening | Pattern masking and injection risk classification are **signals and policies**, not claims of prevention. |
| FR-09 | Streaming lifecycle | Capture start, completion, cancellation, partial stream and provider failure. Settle usage when reported; label the usage `ESTIMATED` honestly when not. Built in Phase 7. |
| FR-10 | Operational interface | Health, readiness, metrics and protected operator queries, with no prompt or response payload leakage. |
| FR-11 | Idempotency | Every mutating request carries a client key. Concurrent same-key requests never execute twice. Chat is synchronous: the first request gets `200`; a same-key request while it runs, or after an unknown outcome, gets `409`; a completed key replays with status `IDEMPOTENT_REPLAY`. There is no `202` and no polling. |
| FR-12 | **PROPOSED** Live-model evaluation run | A fixed question set runs against the real provider; a hand-scored sample is recorded; every cost and latency figure comes from this repository's ledger. |
| FR-13 | Alert delivery (proposed, built in Phase 10 with mail capture) | Alert rules deliver email through Alertmanager; each forced scenario produces one message naming the rule and its owner. |
| FR-14 | **PROPOSED** Cross-provider comparison | The same evaluation set runs through OpenAI and Bedrock; results are deterministic property pass rate, measured latency and measured cost. No quality claim. |
| FR-15 | **PROPOSED** Ledger metadata export | Optional export of ledger checksums and bounded metadata to object storage; tenant-prefixed keys; no prompt or response text; the ledger itself stays append-only. |
| FR-17 | Operator console | A browser console that is a client of the protected API only: the same bearer token, RBAC and audit rows as any caller; no console-only endpoint. The token is held in the tab's memory. A live feed may hint at new calls; the ledger is the record, read after every reconnect. Built in Phase 9. |
| FR-18 | Bounded ledger explorer | Operators list their own tenant's invocations by time and status. The server enforces a range of at most 31 days, at most 200 rows per page and a keyset cursor; the tenant comes from the token and a tenant parameter is refused. Built in Phase 9. |
| FR-16 | **PROPOSED** Incident triage by an external consumer | A separate service (`ops-agent`) investigates alerts with read-only tools and emails findings. The gateway adds no agent code; it exposes metrics, health, readiness and runs as a normal consumer. Since ADR-24 (FR-26) the agent's tool-calling steps pass through the gateway and its ledger. |
| FR-19 | **PROPOSED** Stream responsiveness evidence (Phase 13.1) | For every streamed call the gateway measures time to first token and total stream duration, exposes them as metrics labelled only by model and outcome, and keeps time to first token on the ledger row. An operator can see p50/p95 time to first token per model on the dashboard. No figure is published until measured (FR-21). |
| FR-20 | Data-sensitivity routing (Phase 13.2, ADR-20) | Each request is given a sensitivity level (`PUBLIC`, `INTERNAL`, `RESTRICTED`) from the structured identifiers detected in it and the tenant's policy. Each model in the catalogue declares the highest level it may receive. A request is sent only to a model cleared for its level, **including on failover and from the cache**. When no cleared model is available the request is refused with `SENSITIVITY_BLOCKED` and recorded in the ledger; it is never downgraded to a less trusted model. Only the level is recorded, never the detected values. Built in Phase 13.2; the level is only as good as the pattern detectors. |
| FR-21 | Measured performance evidence (Phase 13.3, built) | A repeatable load test on the stub provider reports p50/p95/p99 latency and error rate for cache hit, provider miss, budget block, sensitivity block and streaming, on stated hardware, with the request count reconciled against ledger rows. It compares virtual threads on and off. It produces no cost figure. |
| FR-22 | Kubernetes reference manifests (Phase 13.4, built, verified on kind) | A Helm chart deploys the gateway with its separate liveness and readiness probes, resource limits, autoscaling, a disruption budget, and egress limited to its dependencies and the provider allow-list. Verified on a local `kind` cluster. It is a reference deployment, not an availability claim. |
| FR-23 | Shared rate limit (built) (Phase 13.5, ADR-21, optional) | A deployment may choose a rate limit shared across replicas so that a tenant's rate holds regardless of replica count. The per-replica limiter remains the default. Behaviour when the shared store is unavailable is stated in ADR-21 and tested. |
| FR-24 | Advisory model grading (built against the stub, calibrated once live) (Phase 14.1, ADR-22, optional) | A prompt owner may ask for an evaluation run's answers to be graded by a model against a versioned rubric. The grade is shown beside the run and labelled advisory; it never changes whether promotion is allowed. Each grading call is governed and recorded like any other call, with its cost. Off unless the operator enables it. A live calibration against hand scores is required before the grade is relied on; one was run on 2026-11-13 (8 items, exact agreement 0.50, within-one 0.75 per criterion). |
| FR-25 | Embedding measurement before fine-tuning (harness only) (Phase 14.2, ADR-23) | The owner can measure an embedding model on a fixed question set, including how many wrong answers the semantic cache would serve at each threshold, and compare two models. A fine-tune on SageMaker is planned (infrastructure off by default) and runs only with a real corpus and an approved spend. |
| FR-26 | Tool calling through the gateway (D1.3.1, ADR-24, built against the stub; one live `gpt-4o-mini` run) | `POST /api/v1/chat` with `taskClass: AGENT_TOOL_STEP` forwards the caller's `tools` to the model and returns the model's `toolCalls` with `finishReason: TOOL_CALLS`; the caller runs its own tools and sends results back as `TOOL` turns. **The gateway never executes a tool**, fetches nothing and holds no loop: one step is one governed invocation with one ledger row. Acceptance: tool names are checked against a per-client allow-list keyed by the token's `azp` (else `client_id`), deny by default (`403 TOOL_NOT_ALLOWED`); malformed tools, a missing `X-Agent-Run-Id`, tools on any other task class or on `/chat/stream` are `400 INVALID_TOOLS`; a run (tenant plus `X-Agent-Run-Id`) is limited to 12 steps and 40 000 charged tokens by default (`429 AGENT_RUN_LIMIT`, no ledger row; configurable); no model with `TOOL_CALLING` is `422 TOOLS_NOT_SUPPORTED` with nothing sent; `TOOL` turns are screened for injection and masked exactly like `USER` turns (the tenant risk policy decides, `422 RISK_BLOCKED`); an agent step reads and writes neither cache; the ledger holds the run id, tool names (identifier-shaped), counts and finish reason and **never arguments, results, schemas or descriptions**; the tenant budget applies to every step. Evidence: guide T19, T21. |
| FR-27 | Tool calling on Bedrock with a capability gate (GW-2, built against a fake Converse endpoint; **live AWS run pending**) | The Converse `toolConfig`, `toolUse` and `toolResult` blocks map to the same normalized shape. Acceptance: only Bedrock models listed as tool-capable (`bedrock-nova-micro`) advertise `TOOL_CALLING`, and a tool step to any other is refused before sending; a malformed or incomplete `toolUse` is `PROVIDER_CONTRACT_FAILURE` (502 through the gateway) after one request; a throttle is mapped without an SDK retry; the ledger holds names and counts only. Evidence: guide T20 (`BedrockToolCallingIT` 6, `BedrockToolCallingGatewayIT` 3, one skipped live IT). The fixtures are written from the API reference, not recorded; the live run is the confirmation. |
| FR-28 | Caller-visible evidence fields (D1.1.5, built) | A `200` carries `dataSensitivity` (and a stream's final event `firstTokenMs`), each equal to the ledger row's value, absent when not classified or no token was produced; a replay carries no level; `SENSITIVITY_BLOCKED` names the level and never a matched value. Fields are additive and optional in the v1 contract. Evidence: guide T8 (`ResponseFieldsIT` 5). |
| FR-29 | Security auditor role and console sign-in (D1.2.3, built) | `SECURITY_AUDITOR` reads its own tenant's ledger metadata, audit events and the review queue, sees no prompt or matched text and writes nothing (chat, budgets, export, prompts and review decisions are `403`). The console signs in through the identity provider with authorization code and PKCE S256 (public client `gateway-console`); the gateway still trusts only tokens it validates. Evidence: guide T16 (`AuditorAccessIT` 5, `ConsoleOidcLoginIT` 3 on a real Keycloak 26.3), and the platform GW-1 run (25 of 25 checks, local). |
| FR-30 | Human review queue (D1.2.4, built) | A call flagged or blocked by the injection screen, or classified `RESTRICTED`, produces a review item in the ledger row's transaction holding ids, hash, reasons, score, level and detector counts, never text. A `RISK_REVIEWER` decides once with a closed label; a second decision is `409`; the caller cannot review their own call. Evidence: guide T17 (`ReviewQueueIT` 5). |
| FR-31 | Drift against a frozen baseline (D1.2.4, built on the stub) | A scheduled job re-runs a frozen, checksum-pinned baseline through the governed path and alerts on regression (a case that passed and now fails, or a score drop beyond a threshold). Evidence: guide T18 (`EvalDriftIT` 3, promtool rules). A real-model baseline needs a paid run and has not been made. |

## 6. Non-Functional Requirements

| ID | Area | Requirement |
|---|---|---|
| NFR-01 | Security | JWT validated for issuer, audience (the `aud` claim must contain the one configured value), expiry and clock skew; RS256 only; key from a JWK set URI (keys refreshed by the decoder) or a fixed public key; services and users share one audience (no service-to-service audience separation); RBAC on every admin endpoint with authorization tests per role |
| NFR-02 | Isolation | Tenant mandatory in every persistence query, cache key, budget key, event payload and operator filter. Cross-tenant access returns `404`, never `403` |
| NFR-03 | Reliability | Bounded provider timeouts, circuit breaker per provider-model, bulkheads with explicit queue limits and timeout budgets, connection-pool ceilings, defined overload response |
| NFR-04 | Governance availability | Governance state is correctness-critical. When it cannot be enforced, calls are rejected with `GOVERNANCE_UNAVAILABLE`. Non-governance infrastructure (cache, aggregation, console) may degrade freely |
| NFR-05 | Consistency | No cross-store atomic transaction is claimed. Postgres is authoritative; Redis is a repaired projection. Dual-write is **recoverable**, not atomic (ADR-16) |
| NFR-06 | Privacy | No raw prompt or response stored by default. Ledger holds checksums, bounded category metadata and redacted diagnostics. Caches are the single documented exception (§7) |
| NFR-07 | Auditability | Every invocation reconstructable from the ledger without provider logs |
| NFR-08 | Cost arithmetic | `BigDecimal` throughout. Pricing version and region retained per row |
| NFR-09 | Observability | Structured logs, traces, metrics and audit events correlate by request id, with **bounded metric label cardinality** — never tenant id, request id, prompt id or prompt text as labels |
| NFR-10 | Performance | Local target is predictable bounded concurrency, not throughput benchmarking. Any production claim requires load-test evidence and dependency sizing. FR-21 (proposed) supplies the first measured figures, for the stated hardware only |
| NFR-11 | Supply chain | Dependency pinning, SBOM generation, image scanning, documented vulnerability triage policy, signed images and provenance if a cloud deployment is claimed |
| NFR-12 | Quality gate | Every phase builds cleanly, passes focused tests, runs a repeatable demo, exercises one failure mode, and is explainable in three minutes without notes |
| NFR-13 | Provenance and licence | The repository is published view-only under a proprietary licence (`LICENSE`) with an AI use policy (`AI_USE_POLICY.md`) that prohibits training, AI-based analysis or reproduction, dataset inclusion and scraping; source files carry a copyright, SPDX and canary header and the README carries the canary marker. These are statements of terms and a means to detect copies, not technical controls. Versions published earlier under Apache-2.0 stay under it to the extent the law requires. Evidence: guide T24. |

## 7. Data Handling — the cache exception, stated plainly

The no-raw-payload rule has exactly one exception, and it is named rather than hidden: **a cache
stores content, because that is what a cache is.**

Both cache tiers therefore carry mandatory controls: tenant-namespaced keys, short TTL, encryption
at rest, exclusion from backups by default, per-tenant purge capability, and **no status as an audit
source**. The ledger stores checksums and is evidence. The cache stores content and is never
evidence. Semantic cache additionally stores minimised, encrypted entries and is off by default.

Local payload capture for debugging requires synthetic data, an explicit feature flag, encrypted
storage, short retention, access audit, and a **startup failure** if enabled outside an approved
environment. "Local only" is not a control.

## 8. Policy Decisions and Deliberate Trade-offs

| Decision | Rationale | Guardrail |
|---|---|---|
| Cache fails open | An optimisation; callers continue at higher latency and cost | Emit cache-degraded telemetry; never an audit source |
| Budget fails closed | A control that degrades to permissive is not a control | Explicit `GOVERNANCE_UNAVAILABLE` response; HA Redis in production; durable records reconciled |
| Postgres authoritative, Redis projected | Redis is not durable by configuration everywhere; a control whose state can vanish is not auditable | Reconciler repairs the projection; provider call blocked until projection succeeds |
| Reserve immediately before the provider call | Avoids reserve/release churn and races on free cache hits | Budget **eligibility** still checked before cache; only the reservation moves later |
| Outbox before Kafka | A durable transaction boundary matters before asynchronous scale-out | Claim only at-least-once delivery with consumer deduplication by event id |
| Pattern masking, not DLP | Useful, with known limits | Test false positives and negatives; state the limit in the README |
| Semantic cache opt-in | Similarity does not establish response interchangeability | Approved task classes only, tenant isolation inside the query, short TTL, recorded similarity metadata |
| Refuse rather than downgrade (FR-20, built) | Sending restricted data to a less trusted model to keep a call alive is a disclosure, not a recovery | Availability for `RESTRICTED` traffic depends on the cleared models only; the refusal is visible in the ledger and on the dashboard |
| Modular monolith first | Real seams without premature distributed operations | No separate deployable until operational need exists |

## 9. Risk Register

| Risk | Impact | Mitigation |
|---|---|---|
| Estimated vs actual usage diverges | False exhaustion or overspend | Reservation state machine, settlement, expiry, reconciliation, pricing provenance |
| Provider timeout after request accepted | Duplicate cost or divergent response | Idempotency key, failure taxonomy, `UNKNOWN_OUTCOME`, no blind failover |
| Redis projection lost | Incorrect permit or deny | Postgres authoritative; reconciler rebuilds; fail closed meanwhile |
| Provider feature mismatch | Leaky abstraction, invalid route | Capability catalogue plus per-adapter contract tests |
| Ledger growth | Slow operator queries, retention cost | Time+tenant partitioning, future-partition creation, archive/delete jobs, query-time bounds, tested restore |
| Telemetry leaks data | Privacy exposure | No body capture by default, redaction, sampling, cardinality controls |
| Evaluation flakiness | Unsafe promotion, unreliable CI | Deterministic stubbed suites, pinned settings, explicit nondeterminism policy |
| Prompt template abuse | Injection via template or system-message capability | Variable validation, no arbitrary expressions, deterministic rendering, checksum over the fully resolved prompt |
| Live feed mistaken for the record | An operator acts on a call that was never recorded, or misses one | The feed carries no replay and no `Last-Event-ID`; hints are shown unconfirmed until the ledger returns the row; the console reads the ledger after every reconnect |
| Restricted data reaches a public model (FR-20, built) | Disclosure outside the approved boundary | Eligibility filter applied before ranking and to every failover candidate; sensitivity part of the cache key; `RESTRICTED` bypasses the semantic cache; release-blocking negative test |
| Sensitivity under-classified (FR-20, built) | Confidential free text treated as `PUBLIC` | Stated limit: classification is only as good as the pattern detectors; tenant policy can raise the minimum level for a tenant (per-prompt minimum not built), never lower it |
| Latency figures quoted out of context (FR-21, proposed) | Overclaim in review or interview | Report states hardware, JVM, image digests and settings; stub provider only; counts reconciled with the ledger |
| Console token exposure | A stolen token acts as the operator | Token held in tab memory only (no storage, no cookie); CORS limited to configured origins with no credentials; short-lived tokens from the identity provider in a real deployment |
| Indirect injection through tool output (FR-26) | A line in a log, a metric label or a runbook steers the model | `TOOL` turns are screened and masked like `USER` turns; the real containment is that the gateway runs nothing and the caller's tools are read-only, RBAC-checked and audited on its side. Risk signalling, not prevention |
| Runaway agent loop (FR-26) | Cost and load from an endless tool loop | Per-run step and token limits in Postgres (429 `AGENT_RUN_LIMIT`), tenant budget on every step; the step that crosses the token limit still completes |
| Tool payload at rest (FR-26) | Arguments or results stored or leaked | Not stored: ledger columns are CHECK-constrained identifiers and counts; agent steps bypass both caches; `PayloadLeakageIT.toolPayloadsDoNotLeak` searches logs, metrics and eight tables |
| Bedrock tool wire shapes differ from the fake (FR-27) | A field name, stop reason or turn-order rule is wrong until a real call | The fixtures are from the Converse reference, not recorded; the live run (`docs/runbooks/bedrock-tool-calling-live.md`) is pending and any difference becomes an ADR-15 entry plus a fixture fix |

## 10. Release Acceptance

An independent reviewer can, from the repository alone:

1. Build it green and run the full test suite.
2. Start it with one command and issue a governed call.
3. Exhaust a tenant budget and see the denial in both the response and the ledger.
4. Kill the budget controller and watch the service reject rather than serve ungoverned traffic.
5. Force a post-send timeout and confirm one charge, not two.
6. Promote a prompt version, watch the gate refuse a regression, and roll back without a deploy.
7. Read a complete trace and a dashboard of cost per tenant per model. Built in Phase 10: Jaeger shows the call's span tree, and the Grafana dashboard reads cost per tenant per model from the rollups as text (money is never a metric). The console's usage screen (Phase 9) shows the same rollups.
8. Find an honest statement separating implemented controls, local demonstrations and production prerequisites.
9. Run an agent step through the gateway (FR-26): see a tool call returned and never executed, a tool outside the client's allow-list refused with 403, the thirteenth step of a run refused with 429, and a ledger row that names the tools and holds none of their arguments or results. Bedrock tool calling (FR-27) is shown against a fake endpoint only; the live AWS run is pending.

## 11. Claim Discipline

No cost or latency figure is published until measured in this repository, from its own ledger rows,
on stated hardware. Three local replicas demonstrate statelessness, not availability. Evaluation is
deterministic property checking, not quality judgement. Masking is pattern detection, not DLP. The
cloud deployment is a reference deployment, not an HA claim. Savings measured in other portfolio
projects stay attributed to those projects.

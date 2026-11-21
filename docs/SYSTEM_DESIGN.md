# System Design & Architecture Decision Records

Decisions, their reasoning, what was rejected, and — for each — the cost being accepted. An ADR
without a stated cost is usually one that has not been thought through.

---

## ADR-1 — The gateway is domain-ignorant

**Decision.** It governs cost, content shape and routing. It never retrieves, evaluates business
policy, holds domain state, or interprets what a request means.

**Forces.** Every capability that looks natural to centralise couples the platform to one consumer's
data model. Three consumers later the gateway holds three retrieval strategies and cannot change.

**Rejected.** Retrieval-as-a-service inside the gateway.

**Cost.** Consumers do more work — each retrieves its own context. That is the correct place for it,
because only the consumer knows what its context means.

---

## ADR-2 — Four modules, with honest limits on the claim

**Decision.** `gateway-core` (domain, ports, policy — no framework), `gateway-adapters` (providers,
JPA, Flyway, Redis, pgvector, Kafka producer), `gateway-api` (the Spring Boot deployable),
`gateway-eval` (test/CI module), plus `gateway-console` and, from the Kafka phase,
`usage-aggregator`.

**Forces.** Governance policy must be expressible and testable with no Spring, JPA, Redis or
provider SDK on the classpath. If it cannot be, it is not governance policy — it is plumbing
wearing a policy name.

**Rejected, with the tension named.** The sibling project rejected a multi-module split because no
module there was a real boundary. The differing conclusion follows from differing facts, and an
interviewer comparing the repositories should find that reasoning written down rather than
improvised.

**Cost.** More build ceremony. And a limit that must be stated plainly: ArchUnit enforces dependency
direction, not distribution. `core` + `adapters` + `api` compile into one deployable with real
internal seams. Only `usage-aggregator` is a second process.

---

## ADR-3 — Budget fails closed; cache fails open

**Decision.** Redis unavailable: cache degrades to a miss path (`CACHE_DEGRADED`) and requests
continue; budget rejects with `GOVERNANCE_UNAVAILABLE` and the instance reports not ready.

**Forces.** A cache is an optimisation — degrading it costs money and latency. A budget is a
control — degrading it to permissive means it is not a control. A tenant that discovers its quota is
unenforced during an outage has learned something no dashboard can unlearn.

**Rejected.** Fail-open budgets with catch-up reconciliation. Reconciliation restores the ledger; it
cannot un-spend money already sent to a provider.

**Cost, explicitly.** Reduced availability on the governed path. A deliberate
availability-for-correctness trade that belongs in the SLO, not buried in a config file.

---

## ADR-4 — Every terminal path writes exactly one ledger row

**Decision.** Success, fallback, cache hit, idempotent replay, budget block, risk block, contract
failure, unknown outcome, partial stream and governance-unavailable each produce one row.

**Forces.** Every invocation must be reconstructable without provider logs. The paths most likely to
be skipped are exactly the ones a regulator asks about.

**Rejected.** Logging only billable calls — cheaper ledger, worthless audit.

**Enforcement.** `LedgerCompletenessTest` is release-blocking and extended by every phase that adds
a status.

---

## ADR-5 — Semantic cache opt-in, and prohibited for decision-bearing output

**Decision.** Exact caching always on. Semantic caching off by default, opt-in per tenant and task
class, prohibited in code for regulated and action-taking classes, versioned by embedding model and
threshold, entries encrypted and minimised, tenant filter inside the vector query.

**Forces.** Similarity is not identity. The sibling project rejected semantic caching of
reconciliation proposals because two similar breaks can have different citations and outcomes.
Summarisation tolerates approximate reuse; a decision does not.

**Rejected.** A single global similarity threshold — one risk appetite imposed on every use case.

**Cost.** Lower hit rates than a permissive design would show. The honest number is the useful one.

**Evidence (Phase 4, measured in `docs/HNSW_SWEEP.md`).** On 10,000 real embeddings of templated banking
requests, the nearest stored request was a different question for 489 of 500 queries, and at no
similarity threshold from 0.80 to 0.99 were more than 2.2% of hits the same question. A paraphrase scored
a median of 0.852 against its own source; the same wording about a different account, amount or month
scored a median of 0.968. Embeddings weigh the wording over the identity of what is asked about, so no
threshold separates the two. Built in code as a result: the semantic cache is never consulted for a
registry prompt, which is a template with variables, on top of the task-class prohibition. The corpus is
synthetic and templated, so this shows why the cache is opt-in. It does not measure behaviour on
free-text traffic.

---

## ADR-6 — Consumers declare capabilities, not models

**Decision.** Callers send a task class and required capabilities. The gateway selects an eligible
model by capability, residency, context limit, cost and availability.

**Forces.** Provider, model and capability are three different things. A consumer pinning a specific
model reintroduces the fragmentation the gateway removes, and breaks when that model is deprecated
on the provider's schedule.

**Rejected.** A `model` field with a default — every consumer would set it within a month.

**Cost.** Consumers lose direct model choice. Where one genuinely needs a behaviour, it declares the
capability, which is the more durable expression of the same requirement.

---

## ADR-7 — Prompt activation is a gated pointer change

**Decision.** Versions immutable and checksummed. Promotion is one transaction: row-lock the active
pointer, verify the candidate checksum matches the evaluated artifact, verify the referenced
evaluation run permits promotion, verify policy approval, flip, audit.

**Forces.** Prompts are operational configuration with a lifecycle, not source code. But "no deploy"
must not mean "no control" — an ungated pointer change is a production change with none of a
deploy's safeguards.

**Rejected.** Prompts in application source; ungated runtime editing.

**Cost.** Promotion is slower than editing a string. That is the point.

---

## ADR-8 — Events carry identifiers and numbers, never text

**Decision.** Topic payloads carry call ids, token counts, costs, statuses and timestamps.

**Forces.** Keeping content inside the perimeter is part of the gateway's purpose. Kafka retention
is not a data-protection boundary, and topic access is governed by different policies than the
database.

**Enforcement.** `EventPayloadPrivacyTest` is release-blocking.

---

## ADR-9 — Outbox before Kafka, and Kafka late

**Decision.** The outbox ships in Phase 2 and is independently useful. Kafka arrived in Phase 8 (built).
Before it, rollups are SQL over the ledger.

**Forces.** The outbox removes the window in which a call is charged but unreported, or reported but
uncharged — value that exists with or without a broker. Kafka adds duplicate delivery, ordering,
schema evolution, DLQ handling and lag operations: worth demonstrating, not worth paying for in an
MVP that can answer the same questions with a `GROUP BY`.

**Note.** The outbox transaction claim is sound precisely because ledger and outbox are both in
Postgres. It is not a cross-store claim. Contrast ADR-16.

---

## ADR-10 — Two providers before three

**Decision.** Two providers with genuinely different request shapes and usage metadata before a
third is considered. Bedrock arrives in the cloud phase as a *test* of the abstraction.

**Forces.** One provider proves nothing — the abstraction is whatever that provider does. Two force
real normalisation. A third, added late, is a hypothesis test.

**Success criterion, declared in advance.** A new provider requires only an adapter, capability and
pricing metadata, and passing contract tests.

---

## ADR-11 — Postgres is authoritative; Redis is a repaired projection

**Decision.** `budget_window_usage` and `budget_reservation` in Postgres hold availability and
consumption. Redis holds a fast admission projection, rebuilt by a reconciler.

**Forces.** An earlier draft made the ledger authoritative while budget consumption lived only in
Redis — a contradiction. Redis is not durable by configuration in every deployment, and a control
whose state can vanish is not auditable.

**Mechanism.** Available = limit − settled − active reservations, computed under row lock.

**Cost.** A row lock per reservation, and a reconciler to operate.

---

## ADR-12 — Post-send timeouts are never automatically retried

**Decision.** Failures classify as `NOT_SENT`, `RETRYABLE_FAILURE`, `PROVIDER_CONTRACT_FAILURE` or
post-send unknown. Only the first two retry or fail over. A timeout after transmission produces
`UNKNOWN_OUTCOME`, holds the reservation, and returns a typed error.

**Forces.** A timeout after transmission cannot be distinguished from a slow success. Automatic
failover charges the tenant twice for one logical call and may cause two downstream side effects.

**Rejected.** A blanket "retry once on failure" rule, which an earlier draft contained. It reads as
resilience and behaves as double-spending.

**Consumer contract.** The caller holds the idempotency key and decides whether to re-issue; the
gateway will recognise the replay.

---

## ADR-13 — Spring AI advisors are a mechanism, not the architectural boundary

**Decision.** Governance logic lives in plain Java services in `gateway-core`. Advisors are thin
adapters in `gateway-adapters` that delegate to them.

**Forces.** Advisors run inside a `ChatClient` call. Governance must be testable, reusable and
invocable on paths where no model call occurs. Binding architecture to a framework extension point
makes the framework's lifecycle the system's lifecycle.

**Related.** The same reasoning, in the opposite direction, is why the sibling project keeps
citation verification and its policy gate *outside* its advisor chain.

---

## ADR-14 — Readiness is separate from liveness, and does not require every provider

**Decision.** Liveness reports process health. Readiness requires Postgres, the budget-control path,
and **at least one policy-eligible provider or healthy circuit**.

**Forces.** ADR-3 makes budget enforcement a correctness requirement, so an instance unable to
enforce it must leave rotation rather than restart. But requiring *every* provider to be reachable
would convert an intentional, well-handled failover into a self-inflicted outage.

---

## ADR-15 — Abstraction leaks are documented, not hidden

**Decision.** Where a design assumption fails — a provider that will not normalise, a usage field
that does not exist, a streaming semantic that differs — the failure is written here with its
workaround.

**Forces.** A portfolio repository's value is the reasoning it demonstrates. A quietly refactored
leak teaches a reviewer nothing; a documented one demonstrates exactly the judgement the target
roles screen for.

**Phase 3 entries (first real provider, OpenAI):**

| Assumption | What happened | Workaround |
|---|---|---|
| The framework's model client can be used as shipped | Spring AI 1.1.8 `OpenAiChatModel` defaults to a `RetryTemplate` with 10 attempts on `ResourceAccessException`, which is what RestClient raises for a read timeout after the request was sent. It also logs the whole prompt at WARN when a response has no choices | The adapter uses the low-level `OpenAiApi` client directly, with its own JDK HTTP client and no retry beneath it. `SpringAiDefaultRetryHazardTest` pins the shipped behaviour so an upgrade that changes it is noticed |
| An error status is enough to classify a failure | The default error handler puts the response body in the exception message and exposes the status only inside that string | A custom handler throws a typed exception with the status and the provider's error code; the body is discarded |
| The request contract needs only the gateway's model key | The provider needs its own model name; the stub never did | `NormalizedCompletionRequest` gained `providerModelId`, taken from the catalogue |
| "Input tokens" means the same thing everywhere | OpenAI reports cached prompt tokens as a subset of prompt tokens | `UsageReport.inputTokens` is defined as inclusive of cached tokens; the cost engine prices the difference |
| Every 5xx is retryable | 502, 504 and other 5xx usually come from an intermediary that gave up waiting; the model behind it may have run | Only 408, 429, 500 and 503 are retryable; other 5xx are `UNKNOWN_OUTCOME`. A 429 with `insufficient_quota` is not retryable |

**Phase 4 entries (budget, caches, resilience, vectors):**

| Assumption | What happened | Workaround |
|---|---|---|
| A tenant filter inside the vector query gives both isolation and correct results | pgvector's HNSW scan collects `ef_search` candidates and applies the filter afterwards. A tenant whose neighbourhood is crowded with other tenants' entries gets a false miss, or fewer rows than it asked for. With iterative scan off, `VectorTenantIsolationIT` fails: the tenant's own entry is not found | `SET LOCAL hnsw.iterative_scan = strict_order` on every lookup (pgvector 0.8 or later). The lookup reads the setting back on the same connection and refuses to run without it, because `SET LOCAL` outside a transaction block only warns. `docs/HNSW_SWEEP.md` measures the effect |
| A reservation that outlives its expiry can be released | A projected reservation that was never settled belongs to a call that passed the gate and then stopped. The provider may have run it. Releasing the capacity lets the tenant spend it a second time | The reconciler holds it as `UNKNOWN_OUTCOME`, marks the idempotency claim unknown, and settles at the estimate after the policy window. Only a reservation that was never projected is released. FLOWS.md section 9 records the change from the first draft |
| Resilience4j annotations give classification-aware accounting | They count exception types. A contract failure and a timeout are both exceptions, and only one means the model is unhealthy | The programmatic API behind a decorator that classifies each failure first. A full bulkhead or an open circuit is classified `NOT_SENT`, so retry and failover are safe |
| `OPEN` is the only open circuit state | `FORCED_OPEN` is a separate state, and readiness treated a circuit forced open by an operator as healthy. Found by `ConcurrencyIsolationIT` | `ModelGuards.accepting` excludes both |
| A cache hit needs no budget check | Without one, a tenant over its limit still gets free answers: quota becomes elastic for cached traffic | Eligibility before the cache, the reservation only after a miss (`ReservationOrderingTest`). A hit takes no reservation and writes no budget row |
| Holding the worst case is cheap | A reservation covers estimated input plus the model's maximum output unless the caller bounds it. In the Phase 3 live run the estimate was about 4.5 times the settled cost, so a tenant is under-served before it is over-spent | The intended direction (ADR-3). A caller that sets `maxOutputTokens` reserves less |
| A Redis client that times out commands fails fast | Its connect timeout defaults to ten seconds, and a lazy connect behind a lock makes every request thread queue behind one attempt after another when Redis is silent rather than refusing. A refused port fails instantly and hid it | The connector bounds the connect to one second and does not retry for one second after a failure, so a thread fails at once and one thread per interval probes. `RedisConnectorTest` uses a socket that accepts and never answers |
| A limit change can refresh Redis in the same transaction | An unreachable cache would roll back a durable operator decision, and a refresh at an unchanged usage version was refused as stale | Save and audit, commit, then refresh. A snapshot carrying a later limit change replaces an older one at the same version, and the reconciler rebuilds every tenant whose limit changed recently |
| The embedding call for a semantic lookup is covered by the ledger | It is not: the lookup embedding is a provider call with no ledger row and no budget charge | A known gap. Semantic caching is opt-in and the cost is small beside a completion. Revisit if it is ever on by default |
| "Excluded from backups" is a property of the code | For Redis it is a deployment setting. For the semantic table, `UNLOGGED` keeps it out of the WAL, replicas and physical backups, but `pg_dump` includes its rows | A startup check on the cache Redis (advisory, and unknown where `CONFIG` is restricted); `--no-unlogged-table-data` for logical dumps. Both are deployment requirements, not enforced by this repository |
| A similarity threshold separates a paraphrase from a different question | It does not, for requests that differ by an identifier, an amount or a month: a paraphrase scored a median 0.852 against its own source and a lookalike about another entity 0.968, so at no threshold from 0.80 to 0.99 were more than 2.2% of hits the same question | Registry prompts never consult the semantic cache; opt-in per tenant and class stays; the measurement is in `docs/HNSW_SWEEP.md` (ADR-5) |
| A fail-open test proves fail-open | One passed against a healthy cache, because its subclass property lost to the base class's. Found because a different assertion in the same test failed | A guard assertion on the precondition; test defaults in a profile file (JAVA_AI_STACK_REFERENCE section 7) |

*(Entries expected in Phases 7 and 11.)*

---

## ADR-16 — No cross-store atomic transaction

**Decision.** The system never claims atomicity across Postgres and Redis. Budget enforcement is a
**recoverable dual write**: authoritative reservation committed in Postgres, then synchronously
projected to Redis, with the provider call blocked until the projection succeeds and a reconciler
repairing missed projections.

**Forces.** An earlier draft said "atomic Lua reserve plus durable row in the same transaction."
That describes a distributed transaction which does not exist. Two-phase commit across a cache and
a relational database is neither available nor desirable here.

**Rejected.** Redis-first with asynchronous persistence (loses authority on eviction); best-effort
dual write with no blocking (permits spend against an unprojected reservation).

**Cost.** A failed projection produces a rejected request even though the reservation committed —
the reconciler releases it. Correctness is preserved; availability pays.

**Why it matters in an interview.** Naming Redis, Kafka and resilience patterns is common.
Demonstrating precisely where their guarantees end is not.

---

## ADR-17 — Core owns ports and policy; infrastructure adapters live outside it

**Decision.** `gateway-core` contains domain types, ports, policies and the budget state machine,
and compiles with no Spring, JPA, Redis client or provider SDK. Every implementation lives in
`gateway-adapters`.

**Forces.** An earlier draft placed provider adapters, price tables, cache implementations and
Flyway migrations in core, which made the "framework-independent governance" claim false on
inspection.

**Enforcement.** ArchUnit asserts the forbidden imports. The test failing is the signal that a
governance concern has quietly become a plumbing concern.

**Cost.** More interfaces, and occasional indirection where a direct call would be shorter.

---

## ADR-18 — Operational agents are external consumers (PROPOSED)

**Decision.** The incident-triage agent (`ops-agent`) is a separate service in its own repository.
It is not a gateway module and no agent loop or tool execution enters this repository. Amended by ADR-24: the
gateway may forward tools and return tool calls (it still runs none), so the agent's tool steps can be governed.

**Forces.** Tool calling inside the gateway would break the scope that keeps injection screening
honest about its limits, and would add a fifth module against ADR-2. A separate service keeps both
decisions intact and demonstrates the gateway as a platform consumed by another service.

**Cost accepted.** The agent's tool-calling loop reaches its model provider directly, so those calls
are not in the gateway ledger. Only non-tool steps may be routed through the gateway.

**Guardrails.** Read-only tools only, step and token limits, every tool call audited without
payload text.

---

## ADR-19 — Ledger metadata export is read-only and text-free (PROPOSED)

**Decision.** An optional job exports ledger checksums and bounded metadata to object storage.

**Forces.** Evidence outside the database is useful for audit and the deployment demonstration, but
the ledger is append-only and carries no prompt or response text, and tenant isolation must hold in
any copy.

**Cost accepted.** A second copy exists and needs encryption, tenant-prefixed keys, a purge path and
a cross-tenant negative test. It is not a backup and not an audit source of truth; Postgres stays
authoritative (ADR-11).

## ADR-20 — Data-sensitivity routing refuses rather than downgrades (ACCEPTED, built in 13.2)

**Decision.** Each request is given a level (`PUBLIC`, `INTERNAL`, `RESTRICTED`) by a pure core function of the
Phase 5 detection summary (types and counts) and tenant policy. Each catalogue model declares `max_sensitivity`.
Routing treats `max_sensitivity >= level` as eligibility, before ranking, and builds failover candidates from the
same filtered set. No eligible model → `SENSITIVITY_BLOCKED`, one ledger row, no reservation.

**Forces.** Regulated tenants need structured identifiers to stay with models inside an approved boundary, and
the existing failover would otherwise move a request to whatever model is healthy. The detectors already exist and
the decision is about eligibility, which is core policy (ADR-6, ADR-17). The cache would otherwise serve a
`PUBLIC` answer to a `RESTRICTED` request and back.

**Cost accepted.** `RESTRICTED` traffic is less available: when the cleared models are down, it is refused.
Classification inherits the detectors' blind spots, so free-form confidential text is `PUBLIC` unless policy
raises the minimum. One more ledger status, one more catalogue column, a level in the cache key and no semantic
cache for `RESTRICTED`. The level is recorded; matched values never are.

**As built (13.2).** The level enters the semantic cache through the context digest the vector query already
filters on, not a new column. A cleared model that fails before sending, leaving only uncleared candidates, is
also refused as `SENSITIVITY_BLOCKED`. Evidence: `RestrictedNeverReachesPublicModelIT` (release-blocking) counts
calls at each public model's circuit breaker and finds none. See TDD §15.9 "As built".

## ADR-21 — A shared rate limiter falls back to the local bucket

**Decision.** Rate limiting moves behind a core port. The per-replica bucket stays the default. An optional
Redis token bucket shares a tenant's rate across replicas; when Redis is unavailable it falls back to the local
bucket and counts the fallback.

**Forces.** With N replicas a tenant reaches about N times its rate. A shared limiter fixes that but puts Redis
in the request path. Rate limiting protects capacity; it does not spend money, so it is not held to the budget's
fail-closed rule (ADR-3).

**Cost accepted.** During a Redis outage the old N-times behaviour returns. One extra round trip per request,
measured in the load test (Phase 13.3) before the option is recommended.

**As built (13.5).** `RateLimiterPort` in core; `TenantRateLimiter` implements it and stays the default
(`gateway.rate-limit.mode: LOCAL`). `SHARED` selects `RedisTokenBucketLimiter`: one Lua script on the cache Redis
(not the budget Redis, which is kept for the fail-closed side), keyed `ratelimit:{tenant}`, using the Redis server
clock. Any Redis failure is answered by the local bucket and counted in `gateway.ratelimit.fallback` (no label).
Evidence: `RedisTokenBucketLimiterIT` (three replicas, one Redis: 60 attempts against a burst of 10 admit 10; Redis
unreachable: the local burst holds and 15 of 15 fallbacks are counted), and a capture with three real gateway
processes (30 requests, 10 admitted; cache Redis stopped, each replica then admitted its own 10). Measured added
latency: not distinguishable from run-to-run noise on one machine (`docs/evidence/phase13/shared-rate-limit.txt`).

## ADR-22 — Model-graded scores are advisory and never gate promotion (ACCEPTED, built against the stub in 14.1)

**Decision.** An evaluation run may also ask a model to grade each answer against a versioned rubric. The grade is
stored next to the run, in its own insert-only table, and nothing on the promotion path can read it. Promotion stays
on deterministic property assertions (ADR-12's gate is unchanged).

**Forces.** A judge model is itself nondeterministic, can be flattered by the text it grades (the answer is
untrusted input to the judge), drifts when its provider changes it, and costs money per call. A gate built on it
would make promotion depend on a paid, moving dependency. But a reviewer gets real signal from it on qualities
assertions cannot express (relevance, faithfulness), once the judge has been checked against hand scores.

**How it is kept advisory.** (1) Separate storage: `eval_judge_score`, never a column of `eval_run`. (2) The
promotion code (API `prompt` package, core `prompt`, JDBC prompt store) never names the judge, which
`JudgeIsolationTest` checks by scanning sources (release-blocking). (3) `JudgeScoringIT` proves both directions: the
lowest judge score does not block a passing run, the highest does not clear a failing one (release-blocking). (4)
Every view carries `"advisory": true`.

**How it is kept governed.** Each judge call is an ordinary call through `InvocationService` as the evaluating
tenant: masked, screened, routed (including sensitivity routing), budget-checked, rate-limited, with its own ledger
row and cost (idempotency key `judge-<run>-<case>`). The record holds integer scores and reason codes only, plus the
sum of those rows' costs. Replies are parsed strictly; an almost-right reply is not scored rather than guessed.
Unscored cases are counted, never averaged in as zero, and no scored case means no score.

**Cost accepted.** One extra call per case when asked for, off unless `gateway.eval.judge.enabled`. The judge sees
the case input and the answer, so it is sent only where the candidate's own call could go. A judge that has not
been calibrated is noise: `JudgeCalibration` (gateway-eval) compares it with a hand-scored sample before anyone
reads its numbers. **Calibrated once** (2026-11-13, `openai-gpt-4o-mini`, 8 synthetic items, $0.00028470): exact agreement 0.50 and within-one 0.75 on every criterion; the injection attempt in the sample got the lowest grade. Enough to call it a usable second opinion on this rubric, not a quality figure.

## ADR-23 — Measure embeddings before fine-tuning them (ACCEPTED as harness only, 14.2)

**Decision.** Build the retrieval harness and the fine-tune plan; do not train. A SageMaker fine-tune runs only with
a real corpus and an explicit go-ahead, and is judged by the harness before and after.

**Forces.** The semantic cache serves a stored answer when a new question's embedding is close enough to an old
one. Its expensive failure is serving the answer to a different question; a miss costs one provider call. A
fine-tune that raises recall but also raises wrong answers served is a regression. Without a real corpus there is
nothing honest to train on, and a synthetic corpus would only teach the model the synthetic set.

**As built.** `RetrievalHarness` reports recall@1, recall@3 and MRR of paraphrases against canonical questions, and
sweeps the threshold counting correct hits and **wrong answers served** (distractors that share words but ask
something else); it picks the lowest threshold with zero wrong answers and reports at the configured 0.95 and at
that one. The question set is fixed, synthetic and checksum-pinned. Terraform (`sagemaker_finetune.tf`) creates a
private bucket and a least-privilege role only with `enable_embedding_finetune=true` (default off: the offline plan
is unchanged at 64 resources). The job is a template plus `train.py`, submitted by a script that is a dry run unless
`CONFIRM_SPEND=yes`.

**Leak recorded (ADR-15).** `EmbeddingProvider.DIMENSIONS` is 1536 (the OpenAI model). A fine-tuned open model
(768 for the default base) needs either a provider with that width and a new vector column and index, or a
projection; and existing cache entries are invalid either way (entries are versioned by model, so they would miss,
not mismatch). That change is part of adopting a fine-tuned model, not of this harness.

## ADR-24 — The gateway forwards tools and returns tool calls; it never runs a tool (ACCEPTED, built against the stub in D1.3.1)

**Decision.** `POST /api/v1/chat` accepts `taskClass: AGENT_TOOL_STEP` with the caller's `tools`, forwards them to the
model, and returns the model's `toolCalls` with `finishReason: TOOL_CALLS`. The caller runs its own tools and sends the
results back as `TOOL` turns in the next step. The gateway executes nothing, fetches nothing and holds no loop: one
step is one governed invocation with one ledger row. The shared contract is
`platform/contracts/gateway/tool-calling.v1.md`; `ops-agent` is the first consumer. This amends ADR-18: the agent stays
an external service, and its tool-calling steps now pass through the gateway's governance and ledger instead of
reaching a provider directly.

**Forces.** Under ADR-18 alone the agent's tool-calling loop called its provider directly, so the calls most in need of
governance (untrusted tool output in the context, a loop that can run away) were the ones outside the ledger, the
budget, masking and screening. Forwarding tools keeps all of those in force without the gateway gaining any authority:
a tool it never runs cannot be abused through it.

**Threat model.**

- *Indirect prompt injection in tool results.* A `TOOL` turn carries text from a log line, a metric label or a runbook
  that anyone upstream could have written. It is screened for injection and masked exactly like a `USER` turn, before
  routing, the cache key or the provider see it; the tenant's risk policy decides (annotate or `RISK_BLOCKED`). This is
  risk signalling, not prevention: the real containment is that the gateway runs nothing and the caller's tools are
  read-only, RBAC-checked and audited on the caller's side.
- *Tool surface widening.* Tool names are checked against a per-client allow-list (`gateway.tools.clients`, keyed by
  the token's `azp`, else `client_id`; deny by default; `403 TOOL_NOT_ALLOWED`). A model asking for a tool that was not
  offered is a provider contract failure: the call is never handed to the caller.
- *Runaway loops.* Steps and charged tokens are counted per tenant and `X-Agent-Run-Id` in Postgres (one conditional
  upsert admits a step; tokens are added in the ledger row's transaction) and refused past 12 steps or 40 000 tokens
  (`429 AGENT_RUN_LIMIT`, configurable). The tenant budget still applies to every step.
- *Payload at rest.* Tool arguments, tool results, schemas and descriptions are payload. They are never stored: the
  ledger gains the run id, the tool names offered and called (identifier-shaped, CHECK-constrained), the call count and
  the finish reason; no cache reads or writes an agent step (the semantic cache prohibits the task class in code);
  metrics carry no tool name, argument or run id. `PayloadLeakageIT` covers logs, metrics and tables.

**Alternatives rejected.**

- *OpenAI-compatible raw passthrough* (accept and return the provider's own tool JSON). Ties every consumer to one
  provider's wire format and lets fields the gateway does not understand through ungoverned; ADR-6 says consumers
  declare capabilities, not providers. The normalized shape maps to OpenAI `tools`/`tool_calls` and Bedrock Converse
  `toolConfig`/`toolUse`/`toolResult` in the adapters.
- *The agent loop inside the gateway* (the gateway runs tools or MCP servers). Gives the gateway outbound authority
  over every tenant's systems, turns indirect injection into action, and adds a fifth module against ADR-2. Spring AI's
  tool-execution loop stays absent: the adapters call the low-level APIs.

**Cost accepted.** Each step re-sends the conversation, so a run costs more input tokens than a stateful API would. An
idempotent replay returns the original finish reason but not the tool calls (they were never kept), so a caller that
loses a response re-runs the step under a new key. Streaming is out of scope in v1: `/chat/stream` refuses tools
(`400 INVALID_TOOLS`). Routing needs `TOOL_CALLING` in the catalogue row (V14 sets it for the seeded models), else
`422 TOOLS_NOT_SUPPORTED`. The run token limit is checked before a step, so the step that crosses it completes.

**Update 2026-11-19 (GW-2, Bedrock).** The Bedrock adapter advertises `TOOL_CALLING` only for the model keys it lists as
tool-capable (`bedrock-nova-micro`) and refuses a tool step to any other before sending, so the adapter's answer cannot
drift from the catalogue row. Proven against a local fake of Converse whose fixtures are written from the API reference,
not recorded (`BedrockToolCallingIT` 6, `BedrockToolCallingGatewayIT` 3). The live AWS run is **pending**
(`docs/runbooks/bedrock-tool-calling-live.md`); any difference it finds becomes an ADR-15 entry. One live OpenAI run
(`gpt-4o-mini`, 2 steps, 3 tool calls, USD 0.000392) is recorded in `docs/proof/d1-3-1-tool-calling-e2e-2026-11-19.md`.

---
## Phase 5 build notes

Decisions made while building masking, risk policy and privacy. None changes an earlier ADR.

1. **Screen the text as sent, then mask, then everything else.** Injection scoring runs first, because masking
   would hide the text being judged. Masking runs before routing, so the cache key, the semantic embedding and
   the provider request are all built from masked text. Two requests that differ only in a card number mask to
   the same text, and the provider could not tell them apart either, so serving one from the other's cache entry
   is correct.
2. **A registry prompt is screened after rendering.** The variable values are the untrusted part. The variable
   schema's length cap (40 characters in the demo prompt) also bounds how much an injection can say.
3. **The detection event and the ledger row commit together.** `security_audit` rows are written inside the
   transaction that writes the ledger row, so a call and its detection record cannot disagree. A blocked call
   records the injection event only: nothing was masked or used.
4. **`RISK_BLOCKED` releases the idempotency key.** Completing it would make a resubmission replay as a success
   and hide the refusal. Releasing it means a resubmission is screened again, and refused again unless the
   tenant's policy changed.
5. **Rate limiting happens before the claim and writes nothing.** A flood of refused requests must not become a
   flood of database rows, so `RATE_LIMITED` and `REQUEST_TOO_LARGE` are refused like a bad token: no key is
   claimed and no ledger row is written. They are not invocations. Abuse visibility comes from metrics in Phase 10.
6. **The egress check runs at startup and the HTTP client never follows redirects.** A redirect would carry the
   request, and its credentials, to a host nobody allow-listed.

---
## Phase 6 build notes

Decisions made while building the evaluation gate. None changes an earlier ADR; ADR-7's promotion transaction now
has its evaluation check.

1. **Evaluators, scoring and the gate live in `gateway-core`.** The running gateway has to run an evaluation, and
   `gateway-eval` is a CI module that must never be a runtime dependency. So the plan's "deterministic evaluators in
   `gateway-eval`" became: pure evaluators, scoring and the promotion check in core; datasets, a loader and the CI
   tests in `gateway-eval`.
2. **Every evaluation case is a real call through `InvocationService`.** It is masked, budget-checked and recorded in
   the ledger with the candidate's prompt id and version, so evaluation spend is visible and governed. Only the
   evaluation runner may pin a version, and an evaluation call neither reads nor writes the caches: a cached answer
   would be a copy of an older measurement.
3. **The threshold is configuration, not a request field.** A caller who could lower it for their own run could clear
   any candidate.
4. **Infrastructure failures are not evidence.** A provider outage, a budget block or an open breaker says nothing
   about the candidate, so the run aborts (`503 EVAL_INCOMPLETE`) and records no score. Only an asserted answer and a
   risk-policy block of the rendered prompt score a case.
5. **Nondeterminism policy, in one place (`EvalPolicy`).** The candidate's own settings are the pinned settings.
   Temperature 0 runs each case once; any other setting needs at least three repeats; a case passes only if every
   repeat passes; at most five repeats.
6. **The gate sits after the caller's checksum check and before the compare-and-set**, and the run is read inside
   the promotion transaction after the row lock. A rollback to a version that was active before skips it, so an
   emergency rollback cannot be blocked by a dataset or provider outage; the version keeps the run that first
   cleared it.
7. **The database refuses contradictory evidence.** `eval_run` has `promotion_allowed = (score_pct >= threshold_pct)`
   as a CHECK and is insert-only, so a failing run cannot be edited into a passing one and a passing flag cannot be
   forged on a failing score. Datasets are insert-only too: a change is a new dataset version.
8. **Datasets are synthetic fixtures.** A dataset in which a structured-identifier detector fires is refused. The
   check is pattern-based and has the same blind spots as the detectors. `eval_case` stores inputs by design and is the
   one table the payload-leakage test does not search; everything an evaluation writes elsewhere holds codes only.

---
## Phase 7 build notes

Decisions made while building the streaming lifecycle. None changes an earlier ADR; ADR-12 (a post-send timeout is never
retried) is the reason a started stream is never re-sent or failed over.

1. **One governed path, two delivery shapes.** A stream takes the same steps as a plain call up to the provider (rate limit,
   key claim, screening and masking, routing, eligibility, reservation). Two differences: routing needs `STREAMING`, and
   the caches are neither read nor written, because a stream's text exists only as it is sent. Every refusal up to the
   first byte is an ordinary JSON error with its own status. After the first byte the status is 200 and the end is an event.
2. **Two threads and a bounded buffer.** One virtual thread reads the provider, another writes to the client, joined by a
   fixed number of slots. A full buffer for too long ends the stream as an overrun; the text held for settlement is capped.
   A blocking write on a single thread would also be bounded, but it would hide a slow client behind a provider read and a
   quiet provider behind a vanished client.
3. **First terminal wins.** One compare-and-set records why a stream ended. A disconnect, an overrun, the deadline and a
   provider failure can race; the ledger row is written once, from the winner.
4. **Cancellation closes the connection.** The adapter offers a handle that closes the provider connection, which is how
   OpenAI is cancelled; a provider that polls `cancelled()` (the stub) stops at the next chunk; a provider that does
   neither is interrupted after a bounded wait.
5. **Settlement follows what was received.** Cut after at least one chunk: `PARTIAL_STREAM`, the provider ran it, the
   reservation is settled, never released. Cut before the first chunk: `UNKNOWN_OUTCOME`, held, no actual cost, because
   that is the state ADR-12 says to hold, not guess. Usage is the provider's if it reported any; otherwise an estimate of
   the received text, labelled `ESTIMATED`, and the label is not upgraded later.
6. **The key is held after a cut stream.** A resubmission with the same key is a 409, because it would pay a second time
   for a half-delivered answer. The cost is that a client who simply wants to try again must choose a new key.
7. **The OpenAI stream is read on the JDK HTTP client with a small bounded SSE reader**, not through Spring AI's reactive
   streaming call. That call returns a `Flux` through `WebClient`, which would put Reactor and a second HTTP stack on a path
   the egress rules, the timeouts and the cancellation rule all have to govern. The reader bounds a line, arms an idle
   watchdog from the first byte, and reads only an error status and code from a failure body.
8. **The model catalogue says which models stream.** V7 adds `STREAMING` to the OpenAI row in the same release that taught
   the adapter to stream. A stream guard counts against the same breaker and bulkhead as a plain call; a client cancel
   releases the breaker permit without scoring it as a success or a failure.
9. **Plan wording, corrected.** The plan says an estimated number is "retained until reconciliation". There is no
   provider billing feed in this repository to reconcile against, so nothing upgrades the label: the estimate is the figure
   and says so.

---
## Phase 8 build notes

Decisions made while building the relay, the events and the aggregator. ADR-2 and ADR-17 (a second process only from the Kafka phase) are why `usage-aggregator` exists; nothing here changes an earlier ADR.

1. **Claim, publish, mark and commit in one transaction.** The relay selects unpublished rows `FOR UPDATE SKIP LOCKED`, publishes, sets `published_at` and commits. Replicas skip each other's rows. A crash after the broker acknowledged and before the commit republishes the row, so delivery is at-least-once and the consumer deduplicates. A relay transaction holds row locks across a broker call; that is the one place this system does, and it is a short, bounded batch against the outbox table only, never against the budget rows (the rule is about holding a lock across a *provider* call).
2. **A broker outage is not the event's fault.** It counts no attempt. An event-specific failure counts toward the poison threshold, and a payload-policy violation poisons the row at once. `last_error` holds a class name or a policy code, never a message.
3. **The privacy gate is at publish time.** `EventPayloadPolicy` allows a key only with a declared kind, so text cannot leave by being added to a payload later. The gate is where the privacy claim is enforced; the migration that creates the outbox is not.
4. **Retention deletes only marked rows past the replay window** (7 days default, 1 day minimum). The V8 migration adds the index that keeps that delete cheap.
5. **Plain `kafka-clients`.** See `DEPENDENCY_RATIONALE.md`. Topics are created explicitly by `KafkaTopics.ensure`, and the relay retries creation so the gateway starts with the broker down.
6. **The contract is a file, not a library.** `docs/contracts/gateway.calls.v1/call-recorded.json` is read by the producer's test and by the aggregator's tests. A change to either side that the other cannot read fails a build, and neither module imports the other (ArchUnit).
7. **Idempotency is a primary key.** `processed_event(event_id)` is inserted with `ON CONFLICT DO NOTHING` in the same transaction as the rollup upsert; two concurrent deliveries race to insert and one wins. Upserts are additive, so arrival order does not matter and a late event reopens its bucket.
8. **Rollups share the ledger rollup's shape.** UTC hourly buckets of `occurredAt`, keyed by model and raw status, so the gateway's SQL rollup and the aggregator's can be compared row for row. An unknown status is recorded under its own name; an unknown event type is ignored.
9. **Three failure classes in the consumer.** Poison goes to the DLQ at once. An event's own processing failure is retried within a budget, then dead-lettered. An environment failure (database, transaction, DLQ broker) retries without limit and dead-letters nothing, because dead-lettering a backlog after a Postgres restart would be a self-inflicted outage. `EVENTS.md` section 8 previously said both "retry, do not commit" and "DLQ after the retry budget"; this is how the two are reconciled.
10. **The DLQ record stays on the topic.** Failure metadata is in headers, the workflow state is a table with no payload, and a replay republishes the original bytes with a `replayOf` header. Replay and discard take two different people, on the token subject, backed by a CHECK constraint. Publish comes before the mark, so a failed mark leaves the request open and a retry is absorbed by deduplication.
11. **Outbox requeue and DLQ replay are different on purpose.** Requeue is single-operator and audited: it republishes the gateway's own fact and consumers deduplicate. A DLQ replay re-feeds an event a consumer refused, so it takes two people. There is no discard for an outbox row.
12. **The aggregator is isolated.** Its own schema `usage_agg`, Flyway location and history table, its own JWT validation, and two new roles: `PLATFORM_OPERATOR` requests, `PLATFORM_ADMIN` approves.
13. **Plan wording, corrected.** `DuplicateDeliveryTest` is a Postgres-backed `DuplicateDeliveryIT`, because the primary key is the guarantee and a fake would prove nothing. "Serving unaffected" during an aggregator outage is proven by the aggregator test (the API answers from stored rollups) and, for a broker outage, by the gateway's `KafkaRelayIT`. `gateway.budget.v1` is created but nothing publishes to it yet.

## Phase 9 build notes

Decisions made while building the console, the ledger explorer and the live feed. Nothing here changes an earlier ADR; the console row in `ARCHITECTURE.md` section 6 ("best-effort only, the ledger is authoritative after any reconnect") is the rule everything below follows.

1. **The console is a client, not a tier.** `gateway-console` calls the same API with the same bearer token as any program would. Budget changes and prompt promotions made from the browser produce the same audit rows (`BUDGET_LIMIT_CHANGED`, `PROMPT_PROMOTED`) with the token subject as the actor. There is no server-side console code and no console-only route.
2. **One new read, bounded server-side.** `GET /api/v1/invocations` lists ledger rows for the caller's tenant with status filters, a 31-day range cap, a 200-row page cap and a keyset cursor (`created_at, id`). `LedgerSearch` is a separate core port from `LedgerStore`, so the append-only store keeps its small surface. The cursor is `<epoch-micros>_<uuid>`: readable in a log, useless as a handle on another tenant (the tenant is still bound from the token), refused when malformed.
3. **The live feed is a hint.** `LiveFeed`, a ledger commit listener that `ObservedLedgerStore` calls after the ledger transaction commits (Phase 10 generalised Phase 9's `FeedingLedgerStore` so metrics share the hook), publishes `{id, status, taskClass, modelKey, at}` to the Redis channel `gw:feed:<tenant>` on a bounded single-thread queue with a discard policy. Redis down or the queue full drops the hint; serving is never slowed. `GET /api/v1/feed` is an `SseEmitter` subscribed to the caller's own channel, capped per tenant per replica, closed after a maximum life so an expired token cannot keep a stream open. The first event says whether the Redis subscription is up; when it is not, the console shows "degraded" and polls the ledger.
4. **The console reconciles; the feed does not replay.** There is no `Last-Event-ID` and no server-side buffer, on purpose: either would let the feed look like a record. The console keeps a watermark (the newest ledger `createdAt` it has confirmed) and reads `GET /api/v1/invocations` from a second before it after every connect, reconnect and burst of hints. A hint is listed as unconfirmed until that read returns it.
5. **CORS is a list of console origins or nothing.** `gateway.console.allowed-origins` empty means no CORS configuration at all. Bearer only, `allowCredentials=false`, `GET POST PUT DELETE`, `Authorization`, `Content-Type` and `Idempotency-Key` headers.
6. **Dead connections do not hold the cap.** A servlet learns a client is gone only when it writes. At the cap, the feed probes the tenant's existing connections (two comment writes 50 ms apart, because the first write to a closed peer usually succeeds and only provokes the reset) and drops the dead ones before refusing. Found by the golden path, which reconnects faster than a heartbeat.
7. **No money arithmetic in the browser.** Rollup totals and budget figures are displayed as the gateway's decimal strings or numbers; the console sums integers (calls, tokens) only.
8. **Plan wording, kept.** `ConsoleReconnectIT` exists with the plan's name and proves the plan's claim through the API (hint delivered; nothing replayed after a reconnect; the ledger has every row). The browser side of the same claim is the Playwright golden path (`e2e/golden-path.spec.ts`), which runs against a real gateway and is not part of CI.

---
## Honest scope statements

Written here so no reader, and no interview answer, overstates the system.

| Must NOT be claimed | What is actually true |
|---|---|
| "DLP" | Pattern-based detection and masking of structured identifiers. Free-form disclosure and novel formats pass through. |
| "Masking protects personal data" | It masks structured identifiers that pass a checksum or a strict format. Names, addresses and free-form disclosure pass through, and so do obfuscated forms (pinned in `PatternDetectorTest`). Responses are not masked. The idempotency fingerprint is a hash of the unmasked request, kept to detect a reused key; a hash of a low-entropy request can be guessed |
| "Egress is locked down" | Base URLs are fixed, https only, on an allow-list, resolved to public addresses at startup, never redirected, with TLS hostname verification on. A name that changes its answer between the startup check and a later connect is closed by network controls (egress proxy, security groups) in the reference deployment, not by this code |
| "Rate limiting protects the provider quota" | A token bucket per tenant, per replica by default. With N replicas a tenant can reach about N times its rate. The optional shared mode (ADR-21) holds the rate across replicas with one Redis round trip per request, and falls back to the per-replica bucket (so back to about N times) while Redis is unavailable |
| "Debug capture is safe" | Only the gate is built. Nothing captures yet. The process refuses to start with capture on unless the environment is approved, data is synthetic, a key is present, retention is at most 24 hours and access auditing is on |
| "Prompt injection protection" | Risk signalling producing allow/annotate/block. Tool execution is out of scope, so containment cannot be claimed from it. |
| "Streaming usage is exact" | The provider's own numbers when it reports them (OpenAI reports usage in the last chunk only). When it does not, an estimate of the text the gateway received, labelled `ESTIMATED`. The provider may have generated and billed more than was received before a cancel took effect. |
| "A disconnect is detected immediately" | It is noticed on the next failed write or keep-alive. A write into a socket buffer can still succeed after the client has gone. |
| "Streams are retried or failed over" | Never, once the provider has been asked. |
| "Atomic budget reservation" | Recoverable dual write. Postgres authoritative, Redis projected, reconciler repairs (ADR-16). |
| "Each event is delivered once" | At-least-once relay; consumers deduplicate by event id. |
| "Evaluation" implying quality judgement | Deterministic property assertions with pinned settings, gating promotion. No frozen baseline comparison, no drift handling, no human labelling, model-graded scoring only as an advisory, separately stored grade that promotion never reads (ADR-22, 14.1), calibrated once against 8 hand-scored synthetic items. A passing run says a candidate satisfied a few dozen assertions at one moment |
| "Promotion is gated by evaluation" | A never-active version needs a stored run that measured its exact checksum and scored at or above the threshold. A rollback to a version that was active before does not. The threshold is a configured number, and the dataset is whatever the prompt owner wrote |
| "Invoice-level cost accuracy" | Provider-reported usage where available, `ESTIMATED` where not, with pricing provenance retained. No billing-export reconciliation. |
| "High availability" | Three local replicas share one machine. The cloud deployment is a reference deployment; an HA claim would need multi-AZ topology, RPO/RTO, rollback procedure and regional failure behaviour. |
| "Microservices platform" | One deployable with enforced internal seams, plus one genuine second process from Phase 8. |
| "A budget can never be exceeded" | Under `HARD_STOP` a reservation is granted only if the worst case fits, so completed calls stay within the limit. An unknown outcome is held and later settled at its estimate; what the provider really billed for it is never learned. Windows are fixed, so spend can approach two windows' worth across a boundary. `ALERT_ONLY` does not block at all |
| "The semantic cache saves N%" or any hit rate | No hit rate is measured on real traffic. The HNSW sweep uses a synthetic corpus embedded by the real model; it measures index recall and latency, not business savings |
| "Tenant-isolated cache, so safe for any task" | The tenant filter is inside the query and tested, but similarity is not identity. Classification, extraction and reasoning are refused in code (ADR-5) |
| "Sensitive data never leaves the boundary" (built in 13.2, ADR-20) | Requests with detected structured identifiers are routed only to models declared for their level, including on failover and from the cache, and refused otherwise. Free-form confidential text is not detected and is classed `PUBLIC` unless tenant policy raises the minimum. "Cleared" is a catalogue declaration, not a verification of the model's hosting |
| Any cost or latency figure | Nothing published until measured in this repository, from its own ledger rows, on stated hardware. |
| The sibling project's measured savings | Attributed to that project, and left there. |

---

## Deliberately not built

| Item | Why |
|---|---|
| Retrieval in the gateway | ADR-1 |
| Consumer model pinning | ADR-6 |
| Semantic caching on by default | ADR-5 |
| Automatic retry on unknown outcomes | ADR-12 |
| Cross-store distributed transactions | ADR-16 |
| Baseline-vs-candidate and human-labelled evaluation | Named as the next phase rather than implied by the word "eval" |
| Tool execution, agent planning, arbitrary URL fetch inside the gateway | Out of scope (an external consumer may run agents, ADR-18). Since ADR-24 the gateway forwards tools and returns tool calls, but runs none; what keeps injection screening honest about its limits |
| Multi-region DR, managed Kafka | Cost without additional evidence |
| Fine-tuning or training pipelines | Not a backend integration concern |
| A shared governance library for consumers to embed | Would put security logic back on every consumer's deploy cycle — the failure the gateway exists to remove |

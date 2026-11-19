# CLAUDE.md — `ai-gateway` standing rules for AI coding assistants

This repository is built with multiple AI tools. These are hard invariants from `TDD.md` and
`SYSTEM_DESIGN.md`. **Do not violate them, and do not "improve" them away.** When a rule seems to
block something reasonable, stop and ask rather than working around it — several of these rules look
arbitrary and are not.

Written in Phase 0, before any production code, deliberately.

---

## Module boundaries

- **Four modules.** `gateway-core` · `gateway-adapters` · `gateway-api` · `gateway-eval`. Plus `gateway-console` (React) and, from Phase 8 only, `usage-aggregator`.
- **`gateway-core` compiles with NO Spring, NO JPA, NO Redis client, NO provider SDK, NO web classes.** If a governance decision cannot be expressed without one of those, it is not a governance decision. ArchUnit enforces this; the test failing means a policy has become plumbing.
- `gateway-adapters` implements core's ports. It never imports `gateway-api`.
- `gateway-eval` depends on core contracts only. It is a **test/CI module, not a deployable**.
- `usage-aggregator` (Phase 8, built) is the second deployable. It depends on **no** gateway module and shares **no** code with them: the contract is the files in `docs/contracts/`, read by both sides' tests. `AggregatorIsIndependentTest` enforces it. It has its own schema (`usage_agg`), its own Flyway location and history table, and its own JWT validation. Do not add a gateway-module dependency to it, and do not add other modules.

## Identity and isolation — highest priority

- **Identity comes only from the validated JWT via `TenantContext`.** Never from a request param, header, body field, path variable, event payload, or LLM output. A tenant header is untrusted even from an internal caller.
- **Every repository read is tenant-scoped in the method signature.** Repositories extend Spring Data's marker `Repository`, **never `JpaRepository`/`CrudRepository`** — those inherit tenant-blind `findById`/`findAll`.
- **Cross-tenant access returns 404, never 403.** A 403 is an existence oracle.
- Tenant filtering in vector queries goes **inside** the SQL, before `ORDER BY`. Never post-filter results.
- Cache keys are tenant-namespaced. Budget keys are tenant-namespaced.
- **The cross-tenant negative tests are release-blocking. Never delete or weaken them.**

## Money and budget correctness

- **Never `double` or `float` for money.** `BigDecimal` and `NUMERIC(18,8)` everywhere.
- **There is no atomic transaction across Postgres and Redis.** Do not write code, comments, or documentation that implies one. The sequence is: Postgres `FOR UPDATE` → commit → synchronous Redis projection → **only then** call the provider. See ADR-16.
- Availability = `limit − settled − active_reservations`. Reservations protect capacity; they are not billed usage. Keep the columns separate.
- Budget **eligibility** is checked before the cache. The **reservation** is taken only after a cache miss, immediately before the provider call. Do not move either.
- Never hold a database row lock across a provider call.

## Failure handling — the rule most likely to be "helpfully" broken

- **A post-send timeout is NEVER retried and NEVER failed over.** Record `UNKNOWN_OUTCOME`, hold the reservation, return a typed error. Automatic retry there charges the tenant twice for one logical call.
- Retry is driven by `FailureClassification` in the executor, **not** by a declarative `@Retry` annotation — an annotation cannot distinguish pre-send from post-send failure, which is the entire distinction that matters.
- Only `NOT_SENT` and explicitly classified `RETRYABLE_FAILURE` may retry or fail over.
- Redis down: cache fails **open**, budget fails **closed**. Never make them consistent with each other — they are different kinds of thing.

## The ledger

- **Every terminal path writes exactly one `invocation_ledger` row.** Success, fallback, cache hit, idempotent replay, budget block, risk block, contract failure, unknown outcome, partial stream, governance-unavailable.
- Adding a new status requires a row in `FLOWS.md` §10 and a case in `LedgerCompletenessTest`. The build fails otherwise.
- The ledger is append-only. No repository method issues `UPDATE` or `DELETE` on it. Retention drops partitions.
- **No prompt or response text in the ledger.** Checksums and bounded metadata only.

## Privacy

- **No prompt or response payload in logs, traces, metrics or events.** Ever. By default.
- Never add `tenantId`, request id, prompt id or prompt text as a **metric label**. Cardinality explodes and it leaks.
- `SimpleLoggerAdvisor` and equivalents are banned outside local development.
- Do not add `toString()` to records that carry prompt content.
- Caches are the single documented exception to no-raw-payload storage, and only with their controls: encrypted, short TTL, tenant-namespaced, excluded from backups, purgeable, never an audit source.
- `security_audit` stores detector type and match **count**. Never the matched value, never surrounding context, never a sample.

## Spring AI usage

- **Advisors are a thin delegation layer.** They contain no policy. If an advisor grows a conditional, the policy has leaked out of `gateway-core` — move it back.
- Do not use `QuestionAnswerAdvisor` or any RAG advisor. Retrieval is not this system's concern (ADR-1).
- Tool calling is allowed only as a pass-through for task class `AGENT_TOOL_STEP` (ADR-24, D1.3.1): the gateway forwards the caller's tool definitions and returns the model's tool calls, and it **never executes a tool**. Tools are allowed only per client allow-list, each agent run has step and token limits, streaming takes no tools, and the ledger stores tool names only. No agent logic inside the gateway: planning, tool execution and loops live in the caller (`ops-agent`).
- Do not auto-configure `ChatClient` beans per provider. Provider selection is a request-time routing decision from the catalogue.
- **Never add `spring-boot-starter-webflux`.** MVC + `SseEmitter` only.

## Streaming

- A stream that has started is **never retried and never failed over**: it cannot say "nothing happened". The idempotency key is held after `PARTIAL_STREAM` or an unknown outcome.
- One terminal per stream: the first of disconnect, overrun, deadline and provider failure wins, and exactly one ledger row is written from it.
- The buffer between provider and client is **bounded**; an overrun terminates the stream, it never grows the heap. Cancellation closes the provider connection.
- Streamed text is a payload: never in the ledger, a log line, a metric tag or an event. Streams neither read nor write the caches.
- Never read a provider stream through Reactor or `WebClient`. The OpenAI stream is read on the JDK client with the bounded reader.

## Prompt registry

- Prompt versions are **immutable** after creation. Only `status`, `activated_at` and `activation_eval_run` may change, and only inside the promotion transaction.
- Templates do substitution only. **No expression evaluation, ever.** Variables are validated against the declared schema; unknown variables are rejected.
- Promotion verifies that the eval run's `candidate_checksum` matches the version being promoted. Do not skip or relax that check.

## Events and the aggregator (Phase 8)

- **Events carry identifiers and numbers only.** `EventPayloadPolicy` allows a key only if it has a declared `EventFieldKind` (`UUID_STRING`, `ENUM_NAME`, `IDENTIFIER`, `SHA256_HEX`, `DECIMAL_STRING`, `INTEGER`, `BOOLEAN`); no kind admits text. A violation poisons the outbox row and names the key, never the value. `EventPayloadPrivacyTest` is release-blocking.
- **The relay claims, publishes, marks and commits in one transaction with `FOR UPDATE SKIP LOCKED`.** `published_at` is the durable marker; retention deletes only marked rows past the replay window. A crash after the broker ack republishes the row: delivery is at-least-once with consumer deduplication. Never describe it otherwise.
- **Money in events is a decimal string**, never a JSON number.
- **The consumer commits an offset only after the record is handled.** An environment failure (database down, transaction unavailable, DLQ broker unreachable) retries without limit and dead-letters nothing; only an event's own failure spends the retry budget.
- **Dedupe is the primary key of `processed_event`**, in the same transaction as the rollup upsert. Its retention is at least the source topic's.
- **DLQ replay and discard take two different people** (token subject), enforced in the service and by a CHECK constraint. Discard takes a reason *code* and a ticket id, never free text. There is no discard for outbox rows. Requeue of an outbox row is single-operator and audited.
- **No tenant, event id or reason text as a metric label.** Plain `kafka-clients`; never spring-kafka.

## The console and the live feed (Phase 9)

- **The console is a client of the protected API and nothing else.** No console-only endpoint, no server component, no path that skips RBAC or the audit row. If a screen needs data the API does not expose, add the endpoint to the API with its role and its tests, then use it.
- **The token lives in the tab's memory.** Never `localStorage`, never a cookie. The console reads claims only to choose screens; the gateway decides on every request.
- **The live feed is a hint, never the record.** Redis pub/sub over SSE: no ordering, no replay, no memory of a disconnected client. The console shows a hint as unconfirmed until the ledger returns the row, and reads the ledger from its last confirmed time after every connect. Do not add replay, `Last-Event-ID`, or anything that would let the feed claim its own truth.
- **Feed messages carry identifiers, enums and a time.** The channel carries the tenant; the message never does. No text, no cost.
- **The explorer is bounded by the server**, not the client: 31 days, 200 rows, keyset cursor, tenant from the token. There is no tenant parameter.
- **No money arithmetic in the browser.** A JavaScript number is a float. Show what the gateway sent; every total is the gateway's.
- CORS allows only the configured console origins, bearer tokens only, no credentials. Empty means none.

## Phasing — do not pull work forward

- Phase 1: modules, stub provider, ledger, idempotency, JWT. **No real provider, no budget, no cache, no AI framework beyond the port.**
- Phase 2: prompt registry, template safety, outbox. Still stub-only.
- Phase 3: first real provider, cost engine, failure classification.
- Phase 4: cache, budget reservation, resilience, semantic cache, HNSW sweep.
- Phase 8 (built): outbox relay, Kafka, `usage-aggregator`, SQL rollups, DLQ.
- Phase 9 (built): `gateway-console`, ledger explorer endpoint, console live feed.
- Phase 10 (built): bounded-label metrics from the committed ledger row, OTel traces, ECS JSON logs, Grafana, alert rules with owners, Alertmanager to a mail-capture container, `deploy/compose.yaml` profiles, `demo/run_faults.sh`. **Never a tenant, request id or cost as a metric; never text in a span.** `MetricCardinalityTest` and `TracePrivacyIT` are release-blocking.
- Phase 11 (built offline): Bedrock adapter (SDK retry off; a post-send timeout is still never retried), ledger export to object storage (text-free, tenant-prefixed, `ExportTenantIsolationIT` release-blocking), distroless images, Terraform that is planned and never applied from here, consumer stand-in in `examples/`. **No agent logic here, and no tool execution** (tool-call pass-through for `AGENT_TOOL_STEP` was added later, ADR-24, D1.3.1): the incident agent is the separate `ops-agent` repository (ADR-18).
- Phase 13.2 (built): data-sensitivity routing (ADR-20). The level comes from the detectors' counts and a tenant minimum (raise only); a model receives only levels up to its `max_sensitivity`, **including on failover**, and the level is part of both cache keys. RESTRICTED never touches the semantic cache. No cleared model means `SENSITIVITY_BLOCKED` (422), never a downgrade. The ledger, event and one metric label carry the level, never what was detected. `RestrictedNeverReachesPublicModelIT` is release-blocking. Do not add a level-less router overload, and do not make `stub-private` fallback-eligible.
- Phase 13.5 (built): `RateLimiterPort` in core; the per-replica bucket is the default, `gateway.rate-limit.mode: SHARED` uses one Lua script on the **cache** Redis and falls back to the local bucket, counted, when Redis does not answer (ADR-21). Never move it to the budget Redis and never make it fail closed.
- Phase 14.1 (built against the stub, calibrated live once): model-graded scoring is **advisory only** (ADR-22). It lives in `eval_judge_score`, never in `eval_run`; nothing on the promotion path (API `prompt`, core `prompt`, JDBC prompt store) may name the judge. `JudgeIsolationTest` and the two blocking cases in `JudgeScoringIT` are release-blocking. Judge calls go through `InvocationService` (governed and ledgered); the record holds integer scores and reason codes, never text. Off unless `gateway.eval.judge.enabled`. A replied score is parsed strictly or not scored, never guessed.
- Phase 14.2 (harness only): `RetrievalHarness` in `gateway-eval`; SageMaker Terraform is behind `enable_embedding_finetune` (default false) and is never applied from here; `scripts/sagemaker_finetune.sh` is a dry run unless `CONFIRM_SPEND=yes`. No fine-tune without a real corpus and a go-ahead; no figure from the stand-in embedders is ever quoted as a model result.
- Phase 13.3 and 13.4 (built): `perf/` (Gatling) is a standalone Maven project outside the reactor and is not a deployable; its figures are published only from a run reconciled with ledger rows. `deploy/helm/ai-gateway` is "reference manifests, verified on kind", never described as HA; the chart holds no secret values and refuses to render an egress rule without a destination.
- Each phase must build green and pass its tests before the next begins.

## Testing

- Real Postgres and Redis via Testcontainers from Phase 1. **Never mock the data layer.**
- Use the singleton container base class. Do **not** add `@Testcontainers`/`@Container` to it — per-class containers make the suite unusable on four cores.
- `*IT` runs via failsafe in `mvn verify`; `*Test` via surefire.
- pgvector image (`pgvector/pgvector:pg16`) from Phase 1, even before vectors are used.

## Documentation honesty

These phrases are **banned** from code comments, commit messages, the README and any document:

| Banned | Correct |
|---|---|
| "atomic" (about budget across stores) | "recoverable dual write" |
| "DLP" | "pattern-based detection and masking" |
| "prevents prompt injection" | "risk signalling" |
| "exactly-once" | "at-least-once with consumer deduplication" |
| "high availability" (about local replicas or the reference deployment) | "demonstration profile" / "reference deployment" |
| "evaluates quality" | "deterministic property assertions" |
| Any cost or latency figure not measured in this repository | omit until measured |

If you find yourself writing a claim that sounds impressive, check it against
`SYSTEM_DESIGN.md` → "Honest scope statements" first.

## Proposed additions (read before suggesting work)

`IMPLEMENTATION_PLAN.md` lists PROPOSED items (3.8, 10.8, 11.9–11.12, Phase 12). They land only in
their phase. The incident agent is an **external repository** (ADR-18): no agent logic, tool execution or
fifth module here. Tool-call pass-through for `AGENT_TOOL_STEP` only (ADR-24, D1.3.1): forward tool definitions, return tool calls, never run a tool. Ledger export (ADR-19) is read-only and text-free. Mocks first; use real
credentials only with explicit go-ahead; never put keys in the repo, logs or chat.

---
## When in doubt

Stop and ask. A wrong guess that compiles is worse than a question, because it will be discovered in
an interview rather than in review.

# ai-gateway — Enterprise LLM Governance Control Plane

![Java](https://img.shields.io/badge/Java-21-orange.svg) ![Spring Boot](https://img.shields.io/badge/Spring_Boot-3.5.x-brightgreen.svg) ![Spring AI](https://img.shields.io/badge/Spring_AI-1.1.x-blue.svg) ![Postgres](https://img.shields.io/badge/Postgres-16_%2B_pgvector-336791.svg) ![Redis](https://img.shields.io/badge/Redis-7-dc382d.svg)

> **Notice: independent demonstration project.**
> This is a generic, fictitious application built to demonstrate software engineering knowledge. It does not contain, reflect or derive from any client's or employer's data, code, functionality, architecture, designs or confidential information, and it is not affiliated with or endorsed by any current or former employer or client. All data is synthetic. Development keys and credentials are throwaway, for local use only. The software is provided "as is", without warranty, and is not intended for production use without independent security review and hardening.

A Java control plane that sits between application teams and model providers. Applications send a
task class and required capabilities; the gateway selects an eligible model, enforces a budget,
masks structured identifiers, resolves a versioned prompt, serves from cache where safe, calls the
provider under bounded failure policy, and writes one evidence row for every outcome — including the
ones that cost money and nobody observed.

> **Postgres decides. Redis projects. Nothing is called until the projection lands.**

```mermaid
flowchart LR
    c[Consumer] --> idem[Idempotency claim]
    idem --> risk[Risk screen · mask · resolve prompt]
    risk --> elig[Budget eligibility]
    elig --> cache{Cache}
    cache -- hit --> led[(Ledger)]
    cache -- miss --> route[Select eligible model]
    route --> res[Reserve: Postgres FOR UPDATE → commit → project]
    res --> call[Provider call · breaker · bulkhead]
    call --> settle[Settle with actual usage] --> led
```

## Status

**Phases 1–10 built, committed and tagged; Phase 11 built offline (Bedrock adapter, ledger export, Terraform plan, container images), committed and tagged; Phase 12 (`ops-agent`) built in its own repository; Phase 13 proposed, 13.1 (stream timing), 13.2 (data-sensitivity routing), 13.3 (load test) and 13.4 (Kubernetes reference manifests) built and uncommitted.** Phase 0 verified the build skeleton, ArchUnit
rules for a framework-free core, Testcontainers wiring, `FOR UPDATE` concurrency, Redis Lua
projection behavior, JTokkit encodings, Spring AI advisor shapes, Resilience4j ordering and OpenAI
usage metadata. Phase 1 adds the normalized contracts and ports, a deterministic stub provider, the
partitioned append-only ledger with partition maintenance, idempotency claims (409 / 422 / replay),
`POST /api/v1/chat` behind JWT + RBAC with tenant taken only from the token, tenant-scoped reads
(cross-tenant 404), one error shape, and separate liveness and readiness probes. Phase 2 adds the
prompt registry: immutable checksummed versions (enforced by a database trigger), one active
version per tenant per prompt (partial unique index), substitution-only templates with
schema-checked variables, a system prompt that only a prompt admin can change, promotion as one
locked transaction, and an outbox event written in the same transaction as every ledger row.
Phase 3 adds the first real provider (OpenAI, behind the `real-provider` profile), a capability
catalogue with versioned, immutable prices, a `BigDecimal` cost engine, usage provenance
(`PROVIDER_REPORTED` or `ESTIMATED`, with the pricing version on the row), and failure
classification that retries only calls which provably never ran. A timeout after the request was
sent is recorded as `UNKNOWN_OUTCOME` with no actual cost and is never re-sent; a release-blocking
test proves one send for one call. From Phase 8 a relay publishes the outbox to Kafka (see "What events do not cover" below). Phase 4 adds the controls around the call. A budget in Postgres is authoritative
(`FOR UPDATE`, then commit, then a synchronous projection to Redis, which is a recoverable dual write,
not one transaction across two stores); if the projection fails, the provider is never called. An
exact cache (in-process, then encrypted in Redis) fails open; the budget fails closed. A reconciler
resolves reservations that a dead process left behind, holding rather than releasing any that may
have reached the provider. Per-model circuit breakers and bulkheads, a per-tenant concurrency cap and
failover that never follows an unknown outcome come with it. An opt-in semantic cache on pgvector,
refused in code for classification, extraction and reasoning and never consulted for a registry prompt,
has its tenant filter inside the vector query. The HNSW parameters were chosen from a measured sweep, and
the same document measures why the cache is opt-in: on templated requests the nearest stored request was a
different question for 489 of 500 queries (`docs/HNSW_SWEEP.md`, on a synthetic corpus). Phase 5 screens every request before it can reach a cache or a
provider: structured identifiers (card numbers by Luhn, IBANs, emails and a few national ids) are masked and
recorded as type and count only, injection-style text is scored and allowed, flagged or refused per tenant, and
a release-blocking test searches every log line, metric tag and evidence table for the payload. Provider
destinations are fixed and checked, an oversized body is refused before it is parsed, each tenant has its own
rate limit, and the process will not start if debug capture is enabled without its controls. The detectors have
blind spots, pinned by tests (`PatternDetectorTest`). Phase 6 puts an evaluation gate in front of prompt promotion: a
version that has never been active can only be promoted with an evaluation run that exists for the tenant, measured
that exact version and checksum, and scored at or above a configured threshold. A deliberately degraded candidate is
refused with its failing cases listed. What that does and does not establish is under "What evaluation does not
cover" below. Phase 7 adds `POST /api/v1/chat/stream`: the same governed path delivered as server-sent events,
with a bounded buffer that ends a stream the client cannot keep up with, cancellation that closes the provider
connection, and one ledger row for however the stream ends. A client that disconnects mid-stream does not un-spend
what the provider produced: the row is `PARTIAL_STREAM`, the reservation is settled, and the usage is the provider's
if it reported any and an estimate labelled `ESTIMATED` if not. What that does and does not establish is under
"What streaming does not cover" below. Phase 8 publishes the outbox to Kafka through a relay and keeps rollups in a second deployable, `usage-aggregator`, idempotent by event id, with a dead-letter queue whose replay and discard take two people. Phase 9 adds `gateway-console`, a React operator console that is a client of the protected API and nothing more: usage from the rollups, a ledger explorer bounded by the server (31 days, 200 rows, keyset cursor, tenant from the token), budget and prompt administration through the audited endpoints, and a live feed that is only a hint. Redis pub/sub over SSE loses what it publishes while a tab is away, so the console reads the ledger after every reconnect, and a Playwright golden path proves the missed calls come back from the ledger. What that does and does not establish is under "What the console does not cover" below. Phase 10 makes it observable without widening what it reveals: metrics counted from the committed ledger row with four bounded labels (provider, model, status, task class; never a tenant, and never cost, which is not a double), a trace per call whose attempt spans show retry and failover in order and carry `gen_ai.*` attributes but no text, ECS JSON logs with the trace id on every line, a Grafana dashboard, twelve alert rules each with an owning team and a runbook section (`docs/RUNBOOK.md`), and Alertmanager mail to a local capture container. `demo/up.sh` starts the stack in profiles; `demo/run_faults.sh` stops Redis, the broker and a gateway, checks each alert fires and its mail arrives, and puts everything back. The thresholds are sized to the demonstration, not tuned against traffic. The seeded price is the provider's list price, not a measured figure. The opt-in live run (3.8) is recorded in
`docs/LIVE_RUN_REPORT.md`; `docs/FEATURE_TESTING_GUIDE.md` shows how to exercise each built feature
by hand, with real captured responses. Items
marked PROPOSED (see below) are planned additions, not approved scope.

This README will be updated as phases land. Until a phase is tagged, treat its capabilities as
designed, not built.

## What makes this different from a proxy

| Concern | What this does |
|---|---|
| **Budget** | Reservation → settlement → release → reconciliation, authoritative in Postgres. Correct when Redis dies, not just on the happy path |
| **Failure** | A post-send timeout is `UNKNOWN_OUTCOME`: never retried, never failed over, reservation held, resolved by explicit policy. Automatic failover there charges twice for one call |
| **Prompts** | Immutable versions, checksum-bound to the evaluation that cleared them, promoted by a gated pointer change with no deploy |
| **Evidence** | One ledger row per terminal outcome — blocked, cached, replayed, failed-over, unknown. An invisible call cannot be audited |
| **Isolation** | Tenant in every query signature, cache key, budget key and vector query. Cross-tenant returns 404. Release-blocking negative tests |
| **Streaming** | Server-sent events with a bounded buffer, cancellation that closes the provider connection, and one ledger row whichever way the stream ends. A disconnect is settled, not forgotten |
| **Honesty** | Every control documents what it does *not* cover (see the ADRs in `docs/SYSTEM_DESIGN.md`) |

## Documentation

`docs/SYSTEM_DESIGN.md` is the one to read first — seventeen ADRs (plus two PROPOSED), each with the cost it accepts.

| | |
|---|---|
| [BRD](docs/BRD.md) · [TDD](docs/TDD.md) | requirements · technical design |
| [Architecture](docs/ARCHITECTURE.md) · [Flows](docs/FLOWS.md) · [Schema](docs/SCHEMA_DESIGN.md) | structure · behaviour · data |
| [System design + ADRs](docs/SYSTEM_DESIGN.md) | decisions and the cost each accepts |
| [Events](docs/EVENTS.md) · [Implementation plan](docs/IMPLEMENTATION_PLAN.md) | topics and delivery guarantees · 11 phases plus a PROPOSED Phase 12 |
| [Stack reference](docs/JAVA_AI_STACK_REFERENCE.md) · [CLAUDE.md](CLAUDE.md) | verified API shapes · standing rules for AI assistants |
| [Phase tracker](docs/PHASE_TRACKER.md) · [Feature testing guide](docs/FEATURE_TESTING_GUIDE.md) | status per plan item · how to exercise each feature by hand |
| [Bugs](docs/BUGS.md) · [Git guide](docs/GIT_GUIDE.md) | every defect found, with the test that pins it · commit, tag and CI routine |
| [Runbook](docs/RUNBOOK.md) · [Dependency rationale](docs/DEPENDENCY_RATIONALE.md) | one section per alert · why each dependency |

## Quick start

The full setup, with every command and the real responses, is `docs/FEATURE_TESTING_GUIDE.md` section 0. In short:

```bash
docker run -d --name gw-pg -p 55432:5432 -e POSTGRES_DB=gateway -e POSTGRES_USER=gateway \
  -e POSTGRES_PASSWORD=gateway pgvector/pgvector:pg16
docker run -d --name gw-redis -p 6379:6379 redis:7-alpine
./mvnw -B -ntp clean install -DskipTests
TOKEN=$(bash scripts/dev-token.sh tenant-a)          # creates a throwaway key pair under private/dev-jwt/
GATEWAY_DB_URL=jdbc:postgresql://localhost:55432/gateway \
GATEWAY_JWT_PUBLIC_KEY_LOCATION=file:private/dev-jwt/public.pem \
java -jar gateway-api/target/gateway-api-0.1.0-SNAPSHOT-exec.jar

curl -s -X POST http://localhost:8080/api/v1/chat \
  -H "Authorization: Bearer $TOKEN" -H "Idempotency-Key: demo-0001" -H "Content-Type: application/json" \
  -d '{"taskClass":"SUMMARY","messages":[{"role":"USER","content":"Summarise break 42"}]}'

curl -N -X POST http://localhost:8080/api/v1/chat/stream \
  -H "Authorization: Bearer $TOKEN" -H "Idempotency-Key: demo-0002" -H "Content-Type: application/json" \
  -d '{"taskClass":"SUMMARY","messages":[{"role":"USER","content":"[[stub:chunks=5]] hello"}]}'
```

**The default profile is deliberately small**: one process, Postgres, Redis, stub provider. That is
the development loop. Profiles:

| Profile | State |
|---|---|
| `real-provider` | built (Phase 3): OpenAI, key from `OPENAI_API_KEY` in the environment only |
| `it` | built: test defaults, loopback egress allowed, short stream timers |
| events (relay) | built (Phase 8): off by default; `GATEWAY_OUTBOX_RELAY_ENABLED=true` and `GATEWAY_KAFKA_BOOTSTRAP_SERVERS` turn it on |
| console | built (Phase 9): `gateway-console` (React + Vite) on its own origin; `GATEWAY_CONSOLE_ORIGINS=http://localhost:5173` lets the browser call the API. Empty (default): no cross-origin access |
| `telemetry`, `scaleout` | built (Phase 10) in `deploy/compose.yaml`: `demo/up.sh telemetry events console scaleout`. Collector, Jaeger, Prometheus, Alertmanager, Mailpit, Grafana; three replicas behind nginx is a demonstration profile only. `demo/run_faults.sh` forces every alert |

## Repository layout

```text
gateway-core/        domain, ports, policies — no Spring, JPA, Redis or provider SDK
gateway-adapters/    provider adapters, JPA, Flyway, Redis, pgvector, Kafka producer
gateway-api/         the Spring Boot deployable: security, controllers, transactions
gateway-eval/        evaluation datasets, loader and CI tests — CI module, not a service (evaluators are in core)
usage-aggregator/    second deployable (Phase 8): consumes gateway.calls.v1, idempotent rollups, DLQ with two-person replay
gateway-console/     operator console (Phase 9): React + Vite + TypeScript, talks only to the protected API; Vitest unit tests, Playwright golden path
scripts/             dev-token.sh: mints a local test JWT
docs/                the document set
-- not yet present (later phases) --
docker/ deploy/aws/  compose profiles · ECS reference deployment, Phases 10 and 11
demo/ load/          seed data · k6, Phases 10 and 11
```

## Proposed additions

Planned, not built, not yet approved scope. Details: `docs/IMPLEMENTATION_PLAN.md`, ADR-18, ADR-19.

| Proposed | Phase |
|---|---|
| Live-model evaluation run (real provider, figures from the ledger) | 3.8 |
| Alertmanager email delivery | 10.8, built against a mail-capture container; no real SMTP |
| Cross-provider comparison, OpenAI vs Bedrock | 11.9 |
| Terraform + GitHub OIDC, deploy, record, destroy | 11.10–11.11 |
| Ledger metadata export to object storage (no text) | 11.12 |
| `ops-agent`: incident triage with read-only tools, separate repository | 12 |
| Time to first token and stream duration, per model | 13.1 |
| Routing by data sensitivity: restricted identifiers go only to cleared models, refused rather than downgraded (ADR-20); built, classification is only as good as the pattern detectors | 13.2 |
| Measured load test on the stub, figures reconciled with the ledger; built, `docs/evidence/LOAD_TEST.md` | 13.3 |
| Helm chart: reference manifests, verified on kind (not HA), `deploy/helm/ai-gateway` | 13.4 |
| Shared rate limiter as an option (ADR-21) | 13.5 |
| README restructure for reviewers | 13.6 |

Mocks first; real credentials last and only with explicit go-ahead. Phase 13 needs neither and is scheduled
after Phases 10 and 11 are committed.

### Phase 13 design in brief (proposed, not built)

**Routing by data sensitivity.** The detectors that already mask structured identifiers also yield a level.
Routing never sends a request to a model that is not cleared for that level, and failover and the cache follow
the same rule:

```mermaid
flowchart LR
    s[Screen · mask] --> cls[Classify level<br/>types and counts only]
    cls --> elig[Budget eligibility]
    elig --> cache{Cache<br/>key includes level}
    cache -- miss --> route[Eligible = capability ∧ max_sensitivity ≥ level]
    route -- none --> blk[SENSITIVITY_BLOCKED<br/>one ledger row, no reservation]
    route --> res[Reserve] --> call[Call cleared model]
    call -- breaker open --> fo[Failover within the same eligible set only]
    fo -- none left --> blk
```

Card numbers, IBANs and national ids make a request `RESTRICTED`; an email makes it `INTERNAL`; tenant policy may
raise the level, never lower it. The ledger and events record the level, never a matched value. A release-blocking
test forces the cleared model's breaker open and proves the public model receives nothing.

**Time to first token.** Measured on the monotonic clock from provider send to the first content chunk, recorded
once from the stream's single terminal, labelled by model and outcome only, and kept on the ledger row.

**Load test and Kubernetes.** Gatling on the stub provider gives the first latency figures, checked against ledger
row counts and run with virtual threads on and off. A Helm chart maps the existing liveness and readiness probes,
drains streams on shutdown and limits egress to the dependencies and the provider allow-list.
## Honest scope

Read this before quoting anything from this repository.

| Not claimed | Actually true |
|---|---|
| DLP | Pattern-based detection and masking of structured identifiers. Free-form disclosure passes through |
| Prompt injection prevention | Risk signalling. Containment comes from the model having no tools and no authority here |
| Atomic budget reservation | Recoverable dual write — Postgres authoritative, Redis projected, reconciler repairs (ADR-16) |
| Exactly-once event delivery | At-least-once; consumers deduplicate by event id |
| Output quality evaluation | Deterministic property assertions with pinned settings, gating promotion. No baseline comparison, no drift handling, no human labelling — a future phase, see "What evaluation does not cover" |
| Invoice-level cost accuracy | Provider-reported usage where available, `ESTIMATED` where not, with pricing provenance |
| High availability | Three local replicas share one machine. The ECS deployment is a reference deployment |
| Microservices platform | One deployable with enforced internal seams, plus one second process from Phase 8 |
| Sensitive data never leaves the boundary (proposed, 13.2) | Requests with detected structured identifiers go only to cleared models, including on failover. Free-form confidential text is not detected and is classed `PUBLIC` unless tenant policy raises it |
| Production latency figures (proposed, 13.3) | Stub-provider figures on stated local hardware only |

### What events do not cover

Phase 8 publishes one fact per terminal call to Kafka and keeps rollups from it in a second process. It does not provide:

- **A once-only delivery guarantee.** Delivery is at-least-once with consumer deduplication by event id. A crash after
  the broker acknowledged and before the relay committed republishes the row; the aggregator counts it once.
- **Authoritative rollups.** The aggregator's rollups are eventually correct. The ledger (and the gateway's own
  `GET /api/v1/usage/rollups`, which reads it) answers anything where correctness matters.
- **Payloads in events.** Events carry identifiers, enums, checksums and numbers. A publish-time policy refuses any
  key without a declared kind, so text cannot leave by being added later.
- **An automatic DLQ.** A record the consumer refuses is parked and alerts on the first entry; replay and discard each
  need a second person. Nothing replays on its own.
- **A broker cluster.** The demonstration profile is one KRaft node (`apache/kafka:3.9.1`) with replication factor 1.

### What the console does not cover

Phase 9 is an operator console over the existing API. It does not provide:

- **A sign-in flow.** You paste a token (`scripts/dev-token.sh` locally). There is no identity provider in this repository.
- **A live record.** The feed is a best-effort hint with no replay and no `Last-Event-ID`. The ledger is the record, and the
  console reads it after every connect.
- **Browser-side money.** Totals are the gateway's. Money arrives as a JSON number and is shown with `toFixed(8)`, exact up to
  15 significant digits (every cost below $10,000,000); sending it as a decimal string would remove even that limit.
- **A security-audit view.** `security_audit` has no read endpoint yet; it would want its own role.
- **The golden path in CI.** CI runs the console's typecheck, unit tests and build. The Playwright run needs a gateway and is
  run locally (`docs/FEATURE_TESTING_GUIDE.md` §9.8).

### What streaming does not cover

Phase 7 delivers a governed call as server-sent events and settles it however it ends. It does not provide:

- **Exact accounting for a cut stream.** When the provider reports usage (OpenAI sends it in the last chunk only), the
  row carries the provider's numbers. When it does not, the row carries an estimate of what the gateway *received*,
  labelled `ESTIMATED`, and the label stays. The provider may have generated, and billed, more than was received before
  the cancellation took effect. There is no provider billing feed here to reconcile against.
- **Instant disconnect detection.** A client that has gone is noticed on the next failed write or the next keep-alive,
  not at the moment it leaves.
- **Retry or failover once a stream has started.** A stream that has begun cannot say "nothing happened", so it is never
  re-sent and never moved to another model. A `PARTIAL_STREAM` or `UNKNOWN_OUTCOME` stream holds its idempotency key: a
  retry is a new key chosen by the client.
- **Caching or replay of streamed text.** A stream neither reads nor writes either cache, and the replay of a completed
  key is the plain JSON replay with no output, because the text was never stored.
- **A status code for a failure after the first byte.** Once the stream has started the status is 200 and the end is an
  `error` event; everything before the first byte (rate limit, key conflict, risk block, budget, no model) is an ordinary
  JSON error.

### What evaluation does not cover

The Phase 6 gate runs **deterministic property assertions** against a candidate prompt version, with the
candidate's own pinned settings, and scores the weighted pass rate. It checks things like "the answer is exactly
one of these labels", "it contains this phrase", "it is at most 12 characters". It does not cover:

- **Answer quality.** A text can satisfy every assertion and still be wrong, unhelpful or misleading. Nothing here
  judges meaning, and nothing uses a model to grade a model.
- **A frozen baseline.** A candidate is scored against fixed thresholds, not against the active version's answers.
  There is no baseline-versus-candidate comparison, so a regression that stays above the threshold is not seen.
- **Drift.** The provider can change a model's behaviour under the same name. A run is evidence about one moment;
  there is no scheduled re-run, no alert on a score that falls, and no rule that a promotion expires.
- **Human review for high-risk prompts.** The only review gates are the existing roles (a system prompt change needs
  a prompt admin) and the checksum the caller names; no workflow asks a person to read sampled outputs.
- **Repeatability.** Temperature 0 is the most repeatable setting a provider offers, not a guarantee. A run of one
  case is one draw; settings not pinned to temperature 0 are required to repeat each case at least three times,
  and a case passes only if every repeat does.
- **Coverage.** A dataset is at most 50 hand-written synthetic cases. Passing it says the candidate handles those cases.

These belong to a future evaluation-depth phase (frozen baseline comparison, drift handling, human review for
high-risk prompts). It is named, not scheduled, and not built.

**No cost or latency figure appears anywhere in this repository until it has been measured here,
from these ledger rows, on stated hardware.**

## Deliberately not built

Retrieval inside the gateway (ADR-1) · consumer-specified model pinning (ADR-6) · semantic caching
on by default (ADR-5) · automatic retry on unknown outcomes (ADR-12) · cross-store distributed
transactions (ADR-16) · tool execution or agent planning inside the gateway · multi-region DR · managed Kafka ·
fine-tuning pipelines · a shared governance library for consumers to embed, which would put security
logic back on every consumer's deploy cycle.

Full reasoning, with the cost each decision accepts: [docs/SYSTEM_DESIGN.md](docs/SYSTEM_DESIGN.md).

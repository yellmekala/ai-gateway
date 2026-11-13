# Architecture

Structure and boundaries. Requirements in [BRD.md](BRD.md); design detail in [TDD.md](TDD.md);
decisions in [SYSTEM_DESIGN.md](SYSTEM_DESIGN.md); delivery order in
[IMPLEMENTATION_PLAN.md](IMPLEMENTATION_PLAN.md).

## 1. Context

```mermaid
flowchart LR
    consumer([Consumer app<br/>e.g. reconcile-ai]):::svc --> lb[nginx / ALB]
    admin([Platform admin]):::human --> console[gateway-console]
    owner([Prompt owner]):::human --> console
    auditor([Security auditor]):::human --> console
    console --> lb
    lb --> api[gateway-api<br/>N stateless replicas]
    api --> pg[(PostgreSQL 16 + pgvector<br/>AUTHORITATIVE)]
    api --> redis[(Redis<br/>projection · cache · pubsub)]
    api -- outbox relay --> kafka[(Kafka — later phase)]
    kafka --> agg[usage-aggregator]
    api -- governed egress<br/>fixed base URLs, allow-listed --> providers[[Model providers]]
    classDef human fill:#1f6feb,color:#fff,stroke:none;
    classDef svc fill:#238636,color:#fff,stroke:none;
```

Consumers hold no provider credentials and name no provider. The gateway is the only component with
egress to model providers. That single property is what the whole design exists to establish.

## 2. Modules

```mermaid
flowchart TD
    subgraph core [gateway-core — no framework on the classpath]
        C1[domain + normalized contracts]
        C2[ports: ModelProvider, LedgerPort, BudgetPort, CachePort]
        C3[policies: routing, budget state machine, failure taxonomy, cost]
    end
    subgraph adapters [gateway-adapters — port implementations]
        D1[provider adapters + capability catalogue]
        D2[JPA entities, repositories, Flyway]
        D3[Redis cache + budget projection]
        D4[pgvector store · Kafka producer]
    end
    subgraph apim [gateway-api — the deployable]
        A1[controllers · SSE · error shape]
        A2[security: JWT, TenantContext, RBAC]
        A3[orchestration + transaction boundaries]
    end
    subgraph evalm [gateway-eval — test/CI module, not deployable]
        E1[datasets · loader · CI tests<br/>evaluators are in core · baseline comparison is a future phase]
    end
    subgraph aggm [usage-aggregator — second deployable, built in Phase 8]
        G1[idempotent consumers → rollups]
    end
    apim --> adapters --> core
    apim --> core
    evalm --> core
    aggm -. event contract only .-> core
```

ArchUnit-enforced rules:

* `gateway-core` compiles with no Spring, no JPA, no Redis client, no provider SDK. A governance decision that cannot be expressed without one of those is not a governance decision.
* `gateway-adapters` never imports `gateway-api`.
* `gateway-eval` depends on core contracts only, and has no production runtime dependency.
* `usage-aggregator` has no compile dependency on the gateway.
* Only the ledger component writes ledger rows; no `double` in cost paths; no `JpaRepository`.

**Honest limit.** Dependency direction is enforced; distributed boundaries are not created.
`core` + `adapters` + `api` are one deployable with real internal seams. ADR-2, ADR-17.

## 3. Security spine

```mermaid
flowchart LR
    req[Request + Bearer JWT] --> f1[JWT validation<br/>issuer · audience · expiry · skew<br/>algorithm allow-list · JWK rotation]
    f1 --> f2[RBAC<br/>@PreAuthorize per role]
    f2 --> f3[Idempotency claim<br/>IN_PROGRESS · 409/202 on race]
    f3 --> f4[Correlation + MDC]
    f4 --> ctrl[Controller]
    ctrl --> svc[Service reads identity ONLY from TenantContext]
    svc --> repo[Repository filtered by tenant → 404 cross-tenant]
    svc --> vec[Vector query filtered by tenant INSIDE the query]
    svc --> egress[Egress: fixed base URLs · DNS/IP allow-list<br/>TLS hostname validation · size limits]
```

Identity flows one way: JWT → `TenantContext` → query parameter. No body field, header, path
variable, event payload or prompt names a tenant. Concentrating every tenant's traffic and every
credential in one service raises the isolation bar rather than lowering it — the cross-tenant
negative test is release-blocking.

## 4. Invocation pipeline

```mermaid
flowchart TD
    req[Request + Idempotency-Key] --> i{Idempotency claim}
    i -- concurrent --> c409[409 / 202]
    i -- completed --> led[Ledger row: IDEMPOTENT_REPLAY]
    i -- claimed --> risk{Injection risk}
    risk -- block --> led
    risk -- pass --> mask[Mask · resolve template<br/>checksum resolved prompt]
    mask --> elig{Budget ELIGIBILITY<br/>read-only}
    elig -- insufficient --> led
    elig -- ok --> cache{Cache<br/>exact → semantic}
    cache -- hit, no reservation --> led
    cache -- miss --> route{Route<br/>capability · residency · limits · sensitivity clearance}
    route -- none eligible --> led
    route -- selected --> res[RESERVE<br/>Postgres FOR UPDATE → commit]
    res --> proj{Project to Redis}
    proj -- failed --> gu[GOVERNANCE_UNAVAILABLE<br/>no provider call] --> led
    proj -- ok --> call[Provider call<br/>timeout · bulkhead · queue cap · breaker]
    call -- NOT_SENT / RETRYABLE --> alt[Fallback candidate]
    call -- post-send timeout --> unk[UNKNOWN_OUTCOME<br/>reservation held<br/>NO retry]
    alt --> settle[Settle: outcome · actual usage<br/>ledger + outbox in ONE Postgres txn]
    call --> settle
    unk --> led
    settle --> led
    led --> resp[Response + usage metadata]
```

**Streaming (Phase 7)** is the same pipeline up to the provider call, with routing that needs `STREAMING` and no cache step,
then a bounded two-thread delivery (see `FLOWS.md` flow 7). It ends in the same single ledger row, settled from the usage
the provider reported or an estimate labelled `ESTIMATED`, and it is never retried or failed over once started.

Six load-bearing properties:

1. **Nothing chargeable precedes the idempotency claim.**
2. **Every terminal path writes exactly one ledger row** — blocked, cached, replayed, failed-over, unknown and failed alike.
3. **Masking precedes caching.** Unmasked text never enters a cache tier.
4. **Eligibility precedes cache; reservation follows the cache miss.** Quota is never elastic for cached traffic, and a free hit takes no reservation.
5. **No provider call until the Redis projection succeeds.** Postgres decided; Redis must reflect it.
6. **A post-send timeout is never retried.** The reservation is held, the caller decides using its key.

## 5. Why this pipeline, and why the sibling project's chain is shorter

`reconcile-ai` has three Spring AI `CallAdvisor`s and keeps retrieval, prompt construction, caching,
citation verification and its policy gate *outside* the chain — because those must run even on a
cache hit, which skips the model call. Here the same test produces a different answer: these
concerns are per-call and cross-cutting across consumers, and the ones that must survive
short-circuits (idempotency, eligibility, ledger) are positioned to do so.

In both systems the advisors are a **mechanism**, not the architecture. Governance lives in plain
Java services in `gateway-core`, invocable with no `ChatClient` present. ADR-13.

## 6. Runtime state

| Concern | Location | Note |
|---|---|---|
| Session | nowhere (JWT) | any replica serves any request |
| **Budget availability** | **Postgres `budget_window_usage`** | authoritative, row-locked |
| Budget admission | Redis projection | repaired by the reconciler; never the decider |
| Idempotency | Postgres | races resolved across replicas |
| L1 / L2 cache | Caffeine / Redis | content store, never audit |
| Active prompt version | Postgres partial unique index | one `ACTIVE` per tenant per prompt |
| Console live feed | Redis pub/sub | **best-effort only**: no ordering, no replay, no memory of a disconnected client. The feed itself does not recover a reconnect; the console does, by reading the ledger, which is authoritative (built in Phase 9) |
| Event publication | `outbox_event` + `SKIP LOCKED` | at-least-once; consumers deduplicate |

## 7. Deployment

**Local.** Default profile is `gateway-api` + Postgres + Redis + stub provider. Profile-driven
additions: `real-provider`, `events`, `console`, `telemetry` and `scaleout`, all built; the containers are in `deploy/compose.yaml` (Phase 10). Three replicas on one
laptop share a machine, disk and kernel — a demonstration of statelessness, not availability.

**Cloud (final phase).** ECS Fargate + ALB + RDS + ElastiCache + Secrets Manager with task-role
identity. This is a **reference deployment, not an HA claim**. Calling it HA would require
documented multi-AZ database and Redis topology, backup RPO/RTO, deployment rollback procedure and
regional provider-failure behaviour — none of which are in scope.

### 7.0 Phase 11 status (built offline, 2026-11-12)

Built: Bedrock adapter, provider comparison harness, distroless images, ledger export (ADR-19), Terraform (validated, planned,
**never applied**), consumer stand-in. Findings that bear on ADR-15's failure rule, found while building the adapter:
the AWS SDK retries by default (turned off, the executor decides); Bedrock's 408 `ModelTimeoutException` is an after-send
failure; the JDK URL connection cannot tell a connect timeout from a read timeout, so both are treated as after-send;
Converse has no seed and needs strict turn order, so such requests are refused before sending; no streaming; the token
estimate uses `o200k_base`, not Bedrock's own count. The incident agent is a separate repository (ADR-18) and is not part of this diagram.

### 7.1 Proposed additions (built offline where noted; the rest PROPOSED)

- **Terraform + GitHub OIDC** for the cloud resources, deploy, record, destroy. No stored AWS keys.
- **Alertmanager email** from the Phase 10 alert rules: built in Phase 10 against a mail-capture container (Mailpit); real SMTP not done.
- **Bedrock comparison** through the same `gateway-eval` set as OpenAI.
- **Ledger metadata export** to object storage (ADR-19), MinIO locally; no text, tenant-prefixed.
- **`ops-agent`** (separate repository, ADR-18): Alertmanager to agent with read-only tools to email.
  It consumes the gateway's metrics, health and logs; it is outside the four modules.

```mermaid
flowchart LR
  am[Alertmanager] --> oa[ops-agent<br/>separate repo]
  oa -->|read-only tools| prom[Prometheus]
  oa --> hl[gateway health + logs]
  oa --> mail[email]
  oa -. non-tool steps .-> gw[gateway-api]
```
## 8. Deliberately not built

Retrieval in the gateway (ADR-1) · consumer model pinning (ADR-6) · semantic cache on by default
(ADR-5) · automatic retry on unknown outcomes (ADR-12) · cross-store atomic transactions (ADR-16) ·
baseline-vs-candidate and human-labelled evaluation (named as a future phase) · multi-region DR ·
managed Kafka · tool execution or agent planning inside the gateway · fine-tuning pipelines · a shared governance
library for consumers to embed, which would put security logic back on the consumer's deploy cycle.

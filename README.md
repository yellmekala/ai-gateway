# ai-gateway — Enterprise LLM Governance Control Plane

![Java](https://img.shields.io/badge/Java-21-orange.svg) ![Spring Boot](https://img.shields.io/badge/Spring_Boot-3.5.x-brightgreen.svg) ![Spring AI](https://img.shields.io/badge/Spring_AI-1.1.x-blue.svg) ![Postgres](https://img.shields.io/badge/Postgres-17_%2B_pgvector-336791.svg) ![Redis](https://img.shields.io/badge/Redis-7-dc382d.svg)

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

**In ten lines**

1. One `POST /api/v1/chat` (and a streaming twin) behind JWT and RBAC; the tenant comes only from the token.
2. The gateway selects an eligible model from a catalogue, so consumers declare capabilities, not models.
3. Budget is checked before the cache; a reservation is taken after a miss and before the provider call (Postgres decides, Redis projects).
4. Structured identifiers are masked and risk-screened before routing; a request carrying one goes only to models cleared for it.
5. Exact cache always on, semantic cache opt-in per tenant; both keys are tenant-namespaced.
6. A post-send timeout is `UNKNOWN_OUTCOME`: never retried, never failed over.
7. Every terminal path writes exactly one append-only ledger row, with no prompt or response text.
8. Events leave through an outbox to Kafka and a second deployable, `usage-aggregator`, with consumer deduplication.
9. A React console, metrics, traces, dashboards and alert rules read the same ledger; the live feed is a hint, never the record.
10. Reference manifests (Helm, verified on kind), Terraform (planned, never applied from here) and a measured load test on the stub.

**Status.** Phases 1–10 built, committed and tagged; Phase 11 built offline; Phase 12 (`ops-agent`) lives in its own repository; Phase 13 (13.1–13.6) built and committed. Phase 14 is built and committed: advisory model grading (14.1, calibrated once live on 8 hand-scored items) and an embedding retrieval harness with a SageMaker fine-tune plan, harness only (14.2). Not yet done: any fine-tune (14.2, no real corpus), live Bedrock figures (11.9), any Terraform `apply` (11.10–11.11) and real SMTP delivery (10.8's last step), all waiting on credentials. Since 2026-11-15: tool calling through `/chat` (D1.3.1, ADR-24) is built, committed and merged (PR #1), with one live `gpt-4o-mini` run (USD 0.000392); Bedrock tool calling (GW-2) is built and tested against a fake Converse endpoint on the working tree, uncommitted, with the live AWS run pending; the repository is under a view-only license (`LICENSE`, `AI_USE_POLICY.md`). Per-phase detail, counts and spend: [`docs/PHASE_TRACKER.md`](docs/PHASE_TRACKER.md). Until a phase is tagged, treat its capabilities as designed, not built.

### Design decisions to ask me about

| Decision | Why | ADR | The test that holds it |
|---|---|---|---|
| A post-send timeout is never retried | A retry after the provider may have processed the call charges twice for one logical call | [ADR-12](docs/SYSTEM_DESIGN.md) | `UnknownOutcomeIT` (release-blocking) |
| Recoverable dual write, not a cross-store transaction | Postgres decides and Redis projects; nothing is called until the projection lands | [ADR-16](docs/SYSTEM_DESIGN.md) | `ReservationSequenceIT`, `ProjectionFailureIT`, `ReconciliationIT` |
| One ledger row per terminal outcome | An invisible call cannot be audited | [ADR-4](docs/SYSTEM_DESIGN.md) | `LedgerCompletenessTest` |
| Cross-tenant access is 404, never 403 | A 403 confirms the resource exists | `CLAUDE.md`, identity rules | `TenantIsolationIT`, `VectorTenantIsolationIT` (release-blocking) |
| Sensitivity routing refuses rather than downgrades, including on failover | A restricted request must not reach an uncleared model | [ADR-20](docs/SYSTEM_DESIGN.md) | `RestrictedNeverReachesPublicModelIT` (release-blocking) |
| Semantic cache is opt-in, with a measured reason | Similarity is not identity; the threshold sweep shows where answers diverge | [ADR-5](docs/SYSTEM_DESIGN.md), [`HNSW_SWEEP.md`](docs/HNSW_SWEEP.md) | `SemanticThresholdEvalIT`, `SemanticCacheEndpointIT` |
| Model grading is advisory and never gates promotion | A judge model is nondeterministic, can be flattered by what it grades, and costs money per call | [ADR-22](docs/SYSTEM_DESIGN.md) | `JudgeIsolationTest`, `JudgeScoringIT` (release-blocking) |
| Budget fails closed, cache and rate limit fail open | Money is protected; capacity and speed degrade gracefully | [ADR-3](docs/SYSTEM_DESIGN.md), [ADR-21](docs/SYSTEM_DESIGN.md) | `RedisTokenBucketLimiterIT`, `ProjectionFailureIT` |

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

`docs/SYSTEM_DESIGN.md` is the one to read first — twenty-four ADRs (ADR-1 to ADR-24), each with the cost it accepts.

| | |
|---|---|
| [BRD](docs/BRD.md) · [TDD](docs/TDD.md) | requirements · technical design |
| [Architecture](docs/ARCHITECTURE.md) · [Flows](docs/FLOWS.md) · [Schema](docs/SCHEMA_DESIGN.md) | structure · behaviour · data |
| [System design + ADRs](docs/SYSTEM_DESIGN.md) | decisions and the cost each accepts |
| [Events](docs/EVENTS.md) · [Implementation plan](docs/IMPLEMENTATION_PLAN.md) | topics and delivery guarantees · delivery plan, Phases 1 to 14 |
| [Stack reference](docs/JAVA_AI_STACK_REFERENCE.md) · [CLAUDE.md](CLAUDE.md) | verified API shapes · standing rules for AI assistants |
| [Phase tracker](docs/PHASE_TRACKER.md) · [Feature testing guide](docs/testing/FEATURE_TESTING_GUIDE.md) · [Manual walkthrough](docs/FEATURE_TESTING_GUIDE.md) | status per plan item · what each test proves and how to run it · every feature by hand with captured output |
| [Bugs](docs/BUGS.md) · [Git guide](docs/GIT_GUIDE.md) | every defect found, with the test that pins it · commit, tag and CI routine |
| [Runbook](docs/RUNBOOK.md) · [Dependency rationale](docs/DEPENDENCY_RATIONALE.md) | one section per alert · why each dependency |

## Quick start

The full setup, with every command and the real responses, is `docs/FEATURE_TESTING_GUIDE.md` section 0. In short:

```bash
docker run -d --name gw-pg -p 55432:5432 -e POSTGRES_DB=gateway -e POSTGRES_USER=gateway \
  -e POSTGRES_PASSWORD=gateway pgvector/pgvector:pg17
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

### Deployment configuration (behind an HTTPS load balancer)

| Variable | Default | Live / demo value |
|---|---|---|
| `GATEWAY_JWT_ISSUER` | `https://issuer.local.example` (placeholder, tests rely on it) | the platform realm issuer, `https://auth.attestlab.pro/realms/platform` |
| `GATEWAY_JWT_JWK_SET_URI` | empty | the realm's JWKS URL |
| `GATEWAY_CONSOLE_ORIGINS` | empty (no cross-origin access) | comma-separated list of exact origins, e.g. the console's https origin. `*` is refused; credentials are never allowed |
| `SERVER_FORWARD_HEADERS_STRATEGY` | `framework` | keep, so `X-Forwarded-Proto/Host` from the ALB are honoured (also on `usage-aggregator`) |
| `GATEWAY_BUDGET_DEFAULT_COST_CEILING_USD` | `5.00` | `0.20` for a public demo: each tenant without its own `budget_limit` row gets USD 0.20 per window (`window-seconds` 86400 = daily), HARD_STOP |
| `GATEWAY_BUDGET_DEFAULT_TOKEN_LIMIT` | `200000` | e.g. `20000` for a demo |
| `GATEWAY_RATE_LIMIT_RPS` / `GATEWAY_RATE_LIMIT_BURST` | `20` / `40` | e.g. `2` / `5` per tenant for a demo |

## Repository layout

```text
gateway-core/        domain, ports, policies — no Spring, JPA, Redis or provider SDK
gateway-adapters/    provider adapters, JPA, Flyway, Redis, pgvector, Kafka producer
gateway-api/         the Spring Boot deployable: security, controllers, transactions
gateway-eval/        evaluation datasets, loader and CI tests — CI module, not a service (evaluators are in core)
usage-aggregator/    second deployable (Phase 8): consumes gateway.calls.v1, idempotent rollups, DLQ with two-person replay
gateway-console/     operator console (Phase 9): React + Vite + TypeScript, talks only to the protected API; Vitest unit tests, Playwright golden path
scripts/             dev-token.sh (local test JWT), judge calibration, embedding eval, SageMaker fine-tune dry run
deploy/              compose profiles, Prometheus and Alertmanager config, Grafana dashboard, Helm chart (Phases 10, 13.4)
infra/terraform/     AWS reference deployment (Phase 11): validated and planned offline, never applied
demo/                fault-injection demo and evidence capture (Phase 10)
perf/                Gatling load test on the stub (Phase 13.3)
examples/            stand-in sibling consumer (Phase 11.8)
docs/                the document set
```

## Additions beyond the core, and their state

Each row says what exists and what does not. Details: `docs/IMPLEMENTATION_PLAN.md`, ADR-18, ADR-19.

| Addition | Phase | State |
|---|---|---|
| Live-model evaluation run (real provider, figures from the ledger) | 3.8 | built, one live run recorded in `docs/LIVE_RUN_REPORT.md` |
| Alertmanager email delivery | 10.8 | built against a mail-capture container; no real SMTP |
| Cross-provider comparison, OpenAI vs Bedrock | 11.9 | harness built and tested on a fake endpoint; no live Bedrock figures |
| Terraform + GitHub OIDC, deploy, record, destroy | 11.10–11.11 | Terraform written, validated and planned offline in CI; never applied |
| Ledger metadata export to object storage (no text) | 11.12 | built, tested against an S3 mock; no live S3 |
| `ops-agent`: incident triage with read-only tools, separate repository | 12 | built in its own repository |
| Time to first token and stream duration, per model | 13.1, built |
| Routing by data sensitivity: restricted identifiers go only to cleared models, refused rather than downgraded (ADR-20); built, classification is only as good as the pattern detectors | 13.2 |
| Measured load test on the stub, figures reconciled with the ledger; built, `docs/evidence/LOAD_TEST.md` | 13.3 |
| Helm chart: reference manifests, verified on kind (not HA), `deploy/helm/ai-gateway` | 13.4 |
| Shared rate limiter as an option (ADR-21); built, `gateway.rate-limit.mode: SHARED` | 13.5 |
| README restructure for reviewers | 13.6, built |
| Tool calling through `/chat` (ADR-24): forwards the caller's tools, returns the model's tool calls, **never runs a tool**; per-client tool allow-list, per-run step and token limits, TOOL turns screened and masked, no cache, ledger keeps run id and tool names only | D1.3.1 | built against the stub; OpenAI and Bedrock mappings unit-tested, never run live; no streaming of tool calls |

Mocks first; real credentials last and only with explicit go-ahead. Phase 13 needed neither and is built.

### Phase 13 design in brief (built)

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
once from the stream's single terminal, labelled by model and outcome only, and kept on the ledger row and returned to the caller in the stream's final event as `firstTokenMs`. `dataSensitivity` is returned on every response whose row is classified, and on `SENSITIVITY_BLOCKED` errors; `POST /chat` has no first-token time.

**Load test and Kubernetes.** Gatling on the stub provider gives the first latency figures, checked against ledger
row counts and run with virtual threads on and off. A Helm chart maps the existing liveness and readiness probes,
drains streams on shutdown and limits egress to the dependencies and the provider allow-list.
## Test evidence

Test reports of 2026-11-19 (summed from the surefire and failsafe XML reports): **514 unit and 408 integration tests, 5 skipped** (they need a key or live AWS; GW-2 added 9 Bedrock tool ITs against a fake Converse plus 1 skipped live IT; an earlier line of this README said 407, the difference being whether the skipped live IT is counted, **to be confirmed by one fresh full run**), 0 failed, plus 18 Vitest
specs (18 of 18 and the build OK after the source headers) and 7 Playwright specs (last run 2026-11-18). Stub provider only, no spend. CI has not yet run the working-tree changes (the Bedrock tool ITs): CI run id pending push. Per-feature detail, expected output and failure modes:
[docs/testing/FEATURE_TESTING_GUIDE.md](docs/testing/FEATURE_TESTING_GUIDE.md).

| Feature | Tests | How to run | Last result | Where |
|---|---|---|---|---|
| One call, one ledger row; idempotency | `LedgerCompletenessTest`, `IdempotencyRaceIT` | `./mvnw -B -ntp verify` | green, 2026-11-18 | CI `verify` |
| JWT, token lifetime, tenant isolation | `ChatEndpointIT`, `ServiceTokenIT`, `TenantIsolationIT` | same | green, 2026-11-18 | CI `verify` |
| Unknown outcome never retried | `UnknownOutcomeIT` | same | green, 2026-11-18 | CI `verify` |
| Budget reservation | `BudgetReservationConcurrencyIT`, `BudgetStoreIT` | same | green, 2026-11-18 | CI `verify` |
| Exact and semantic caches | `CacheControlsIT`, `SemanticCacheIT`, `CacheFailOpenIT` | same | green, 2026-11-18 | CI `verify` |
| Masking, risk, sensitivity routing | `PayloadLeakageIT`, `RestrictedNeverReachesPublicModelIT` | same | green, 2026-11-18 | CI `verify` |
| Streaming and `STREAM_CAPACITY` | `StreamingIT`, `StreamCapacityTest` | same | green, 2026-11-18 | CI `verify` |
| Response fields (D1.1.5) | `ResponseFieldsIT` (5) | `-pl gateway-api -am verify -Dit.test=ResponseFieldsIT` | 5 of 5, 2026-11-18 | CI `verify` |
| Prompt registry, eval gate, promotion | `PromptRegistryIT`, `PromotionTransactionIT`, `EvalGateIT` | same; `-pl gateway-eval -am test` | green, 2026-11-18 | CI `verify`, `eval` |
| Outbox, Kafka, aggregator, DLQ | `OutboxTransactionalIT`, `KafkaRelayIT`, `DlqIT`, `RollupIT` | same | green, 2026-11-18 | CI `verify` |
| Resilience and rate limits | `ConcurrencyIsolationIT`, `RateLimitIT` | same | green, 2026-11-18 | CI `verify` |
| Telemetry and alert rules | `PrometheusEndpointIT`, `TracePrivacyIT`, promtool rule tests | same; CI job `telemetry` | green | CI `verify`, `telemetry` |
| Ledger export, advisory judge | `ExportIT`, `JudgeScoringIT` | same | green, 2026-11-18 (S3 mock) | CI `verify` |
| Hand-run guide, Phases 1 to 7 | `private/scratch/verify_guide.sh` | gateway on the stub, then the script | 64 passed, 0 failed, 2026-11-18 | local |
| Console unit tests | 18 Vitest specs | `cd gateway-console && npm test` | green | CI `console` |
| Console golden path and SSO sign-in | `e2e/golden-path.spec.ts` (4), `e2e/oidc-login.spec.ts` (3) | `cd gateway-console && npm run e2e` | 7 passed, 2026-11-18 (stub, scripted IdP) | CI `e2e`, local |
| Security auditor role, console OIDC login (D1.2.3) | `AuditorAccessIT` (5), `ConsoleOidcLoginIT` (3, real Keycloak 26.3) | `-pl gateway-api -am verify -Dit.test=AuditorAccessIT+ConsoleOidcLoginIT` | 8 of 8, 2026-11-18 | CI `verify` |
| Review queue for high-risk prompts (D1.2.4) | `ReviewQueueIT` (5), `ReviewPolicyTest` | `-Dit.test=ReviewQueueIT` | 5 of 5, 2026-11-18 | CI `verify` |
| Drift vs frozen baseline (D1.2.4) | `EvalDriftIT` (3), `DriftCheckTest`, `DriftBaselineFileTest`, promtool `GatewayEvalDrift*` | `-Dit.test=EvalDriftIT`; CI job `telemetry` | 3 of 3, promtool SUCCESS, 2026-11-18 | CI `verify`, `telemetry` |
| Tool calling through `/chat` (D1.3.1) | `ToolCallingIT` (7), `ToolStepServiceTest` (6), `AgentRunStoreIT` (3), `OpenAiToolMappingTest` (4), `BedrockToolMappingTest` (5), `PayloadLeakageIT.toolPayloadsDoNotLeak`, `ConsumerContractIT.toolCallingShapes` | `-pl gateway-api -am verify -Dit.test=ToolCallingIT` | green, 2026-11-19 (stub; no live provider) | CI `verify` |
| Helm, Terraform, load test | `helm lint`, `kubeconform`, `terraform plan` offline; Gatling | CI; `perf/run.sh` | green; load figures in `docs/evidence/LOAD_TEST.md` | CI, local |
| Tool calling, live and end to end (D1.3.1) | gateway plus ops-agent in gateway mode, real Keycloak, stub then `gpt-4o-mini` | `docs/proof/d1-3-1-tool-calling-e2e-2026-11-19.md` | stub run PASS; one live run, 2 steps, 3 tool calls, USD 0.000392, 2026-11-19 | local, one run |
| Sensitivity routing, end to end (13.2) | `SensitivityRoutingIT`, `SensitivityRoutingTest`, `SensitivityClassifierTest`, `SensitivityCacheKeyTest` | default build; capture in `docs/evidence/phase13/sensitivity-routing.md` | green; capture: restricted call routed to `stub-private`, 422 `SENSITIVITY_BLOCKED` when it could not send, 2026-11-13 | CI `verify`, local capture |
| Time to first token, stream duration (13.1) | `StreamTimingIT` | default build; `docs/evidence/phase13/stream-timing.md` | green; stub timings only, no latency claim | CI `verify`, local capture |
| Shared rate limiter (13.5, ADR-21) | `RateLimitIT`, `TenantRateLimiterTest` | default build; `docs/evidence/phase13/shared-rate-limit.txt` | green; three replicas: 10 x 200 and 20 x 429 in shared mode, local fallback when Redis is stopped (fallback counter rose), 2026-11-13 | CI `verify`, local capture |
| Ledger export, no text (11.12, ADR-19) | `ExportIT`, `ExportTenantIsolationIT`, `LedgerExportPolicyTest` | default build; `docs/evidence/phase11/ledger-export.md` | green; capture against an S3 mock: the marker text was found 0 times in the object | CI `verify`, local capture (S3 mock only) |
| Cross-provider comparison harness (11.9) | `ComparisonHarnessIT`, `ComparisonReportTest`; `BedrockComparisonIT` and `OpenAiComparisonIT` are opt-in | default build | harness green against a fake endpoint; **pending: live Bedrock figures (needs AWS credentials)** | CI `verify` |
| Bedrock adapter | `BedrockContractIT`, `BedrockGatewayIT`, `BedrockToolMappingTest` against `FakeBedrockServer` | default build | green on a fake server; **pending: live Bedrock (needs AWS credentials)** | CI `verify` |
| Live model run (3.8) | `LiveRunIT` (opt-in, key needed) | `docs/LIVE_RUN_REPORT.md` | one run of 6 calls, `gpt-4o-mini`, figures read from the ledger, 2026-11-09; a sample, not a benchmark | local, paid |
| Judge calibration, retrieval harness (14.1, 14.2) | `JudgeScoringIT`, `JudgeIsolationTest`, `RetrievalHarnessTest` | `docs/evidence/phase14/` | judge end to end on the stub; one live calibration of 8 cases (exact agreement 0.50 per criterion); the harness self-test uses stand-in embedders and is not a model result | CI `verify`, local |
| Container image, sibling consumer (11.2, 11.8) | image check, `examples/sibling-consumer` | `docs/evidence/phase11/image-check.txt`, `sibling-golden-path.md` | nonroot distroless image, graceful shutdown exit 143; three calls and their replays recorded, 2026-11-12 | local |
| Helm on kind (13.4) | `deploy/helm/ai-gateway`, kind rollout script | `docs/evidence/phase13/kind/` | rollout in 58 s, 127 calls all 200, 127 ledger rows, 4 of 4 checks PASS; not HA | local |
| Terraform plan, SageMaker fine-tune dry run (11.10, 14.2) | `terraform plan` offline, `scripts/sagemaker_finetune.sh` without `CONFIRM_SPEND` | `docs/evidence/phase11/terraform-plan.txt`, `phase14/sagemaker-plan.txt` | plans only (64 to add; 70 with the fine-tune flag); the dry run uploaded nothing; **pending: any apply or fine-tune (needs AWS credentials and approval)** | CI plan, local |

The end-to-end proof for tool calling is `docs/proof/d1-3-1-tool-calling-e2e-2026-11-19.md` (local runs; CI covers the stub tests only).

### Evidence by feature, 2026-11-12 to 2026-11-19

Each block below is one feature: what was checked, the setup and the actual result, then why it is built that way, the
trade-offs, what the evidence does not cover and what is pending. The full per-feature sections (T19 to T43) with every
class count and capture are in [docs/testing/FEATURE_TESTING_GUIDE.md](docs/testing/FEATURE_TESTING_GUIDE.md). CI run ids
are read from `gh run list`; nothing on the working tree has a CI run yet.

#### Tool calling through `/chat` (D1.3.1, ADR-24; commit `2694b5b`, PR #1)

| Check | Setup | Result |
|---|---|---|
| Round trip, ledger | `ToolCallingIT` (stub, real Postgres and Redis) | 7 of 7; one ledger row per step, same run id |
| Allow-list | per-client, deny by default | 403 `TOOL_NOT_ALLOWED` (tests, and with real Keycloak tokens end to end) |
| Request shape | eight bad bodies, no run id, `/chat/stream` | 400 `INVALID_TOOLS` each |
| Run limits | 12 steps, 40 000 tokens; `AgentRunStoreIT`: 20 concurrent steps | 13th step 429 `AGENT_RUN_LIMIT`, no row; exactly 12 admitted of 20 |
| No tool-capable model | catalogue row without `TOOL_CALLING` | 422 `TOOLS_NOT_SUPPORTED`, nothing sent |
| Injection guard on TOOL content, cache bypass | `ToolCallingIT` | 422 `RISK_BLOCKED` with an `INJECTION` audit row; agent steps read and write no cache |
| Ledger holds names and counts only | `PayloadLeakageIT.toolPayloadsDoNotLeak`, V14 CHECKs | no arguments, results, schemas or descriptions in logs, metrics or eight tables |
| CI | `ci` runs 44439544776 (`2694b5b`) and 44443485636 (PR merge) | success, success |

*Why.* The agent's tool loop used to reach its provider directly, outside the ledger, budget, masking and screening.
Forwarding tools brings those into force while the gateway executes nothing, so a tool it never runs cannot be abused through it.

*Trade-offs.* Forwarding versus executing tools in the gateway: execution would give it outbound authority over every tenant
(blast radius) and turn indirect injection into action; the cost is that each step re-sends the conversation. Per-client
allow-list versus a global list: a client can only offer what an operator granted it; the cost is a configuration change per
tool. Cache bypass: correctness over savings, so agent steps never save cost.

*Not covered.* No streaming of tool calls, no `tool_choice`, text results only; injection screening is risk signalling; a
replay returns the finish reason but not the tool calls. *Pending.* None for the stub path.

#### End to end and one live run (E-50, E-51; local)

| Check | Setup | Result |
|---|---|---|
| Stub, happy path | gateway, ops-agent in gateway mode, real Keycloak 26.3 | run `DONE`, 3 steps, 2 tool calls, 3 ledger rows; 764 tokens in `agent_run_usage` |
| Error paths | curl with real tokens | 403, 400 (six cases), 12 x 200 then 429, replay 200, 422 as designed |
| Live `gpt-4o-mini` | one run, key in the gateway process only | 2 steps, 3 tool calls, 1771 in / 210 out tokens, USD 0.000392 (cap USD 0.25), `DONE`, report parsed |

*Why.* The run found a defect the tests could not (ops-agent required status `SUCCEEDED`, the gateway answers `OK`; fixed in
ops-agent). *Trade-offs.* One live run is a sample and costs money; the stub's scripted arguments prove the round trip, not
triage quality. *Not covered.* CI (local only); 403 and 429 driven from ops-agent against the real gateway; the ops-agent
image. *Pending.* None. Proof: `docs/proof/d1-3-1-tool-calling-e2e-2026-11-19.md`.

#### Bedrock tool calling and capability gate (GW-2; working tree, uncommitted)

| Check | Setup | Result |
|---|---|---|
| Capability gate | `BedrockToolCallingIT.capabilityGate`; gateway IT with the catalogue row changed | only `bedrock-nova-micro` advertises `TOOL_CALLING`; another model is refused before sending (0 requests); 422 `TOOLS_NOT_SUPPORTED` through the gateway |
| Two-step loop | adapter and whole gateway against a fake Converse endpoint | `TOOL_CALLS` then `STOP`; provider-reported usage per step; 2 ledger rows `BEDROCK`, names and counts only |
| Parallel and malformed `toolUse` | `BedrockToolCallingIT` | order and ids kept; malformed is `PROVIDER_CONTRACT_FAILURE`, one request, 502 through the gateway |
| 429 mapping | fake answers `ThrottlingException` | `RETRYABLE_FAILURE`, exactly 1 request (no SDK retry) |
| Count | failsafe reports 2026-11-19 | `BedrockToolCallingIT` 6, `BedrockToolCallingGatewayIT` 3: 9 pass; `BedrockToolCallingLiveIT` 1 skipped |

*Why.* Routing decides from the catalogue, but the adapter used to claim every Bedrock model takes tools; it now answers from a
short list and refuses the rest, so a model added without tool support is never sent a tool step.

*Trade-offs.* A fake endpoint versus recorded fixtures: free and in CI, but the fixtures are written from the Converse
reference, not recorded, so field-level differences stay unconfirmed until the live run. A key list in code plus the
catalogue: two places to keep in step, failing closed.

*Not covered.* No real AWS call: no quality, latency or cost figure. *Pending.* **Live run (needs AWS credentials, a region,
Nova Micro access; one Maven command in `docs/runbooks/bedrock-tool-calling-live.md`); CI run id: pending push.**

#### `PayloadLeakageIT` flake fix (`300a310`, CI 44423904342 success)

| Check | Setup | Result |
|---|---|---|
| Random ids no longer match | UUIDs, 16-plus hex ids and timestamps are blanked before the fragment search | `PayloadLeakageIT` 5 of 5; the previous commit's `ci` run 44420406768 failed (cause to be confirmed) |

*Why.* A random id can contain a short fragment such as `4111` by chance. *Trade-offs.* Scrubbing could hide a payload that
looked like an id; the check still fails on any other fragment. *Not covered.* Test code only. *Pending.* None.

#### View-only license, AI use policy, source headers (`a933e19`, `25bb233`)

| Check | Setup | Result |
|---|---|---|
| License, policy | `LICENSE`, `AI_USE_POLICY.md` | present; replace Apache-2.0 from `a933e19` on |
| Headers | copyright, SPDX and canary lines on source files | 530 files changed, 1590 insertions; one `.d.ts` without a header |
| Console after headers | `npm test`, `tsc -b && vite build` (E-58, local) | 18 of 18, build OK |
| CI | `a933e19` run 44445735392 failed in job `e2e` (Maven download); PR merge `d7262f5` run 44446081406 | failure (to be confirmed as infrastructure), success; none found for `25bb233` |

*Why.* The repository is published to be viewed; the terms and a canary marker make copies detectable. *Trade-offs.* Control
over reuse instead of an open license; the policy is a statement, not a technical control. *Not covered.* Not legal advice;
earlier Apache-2.0 versions stay under it as the law requires. *Pending.* CI for `25bb233`.

#### Platform login proofs INT-2, INT-3, GW-1 (platform repository; E-59 to E-61; local, CI run id pending push)

| Check | Setup | Result |
|---|---|---|
| INT-2 | three real Alertmanager containers, client credentials | 13 of 13 checks |
| INT-3 | service tokens against this gateway, ops-agent, EKA | 27 of 27 checks |
| GW-1 | scripted PKCE login, three console users | 25 of 25 checks; roles as designed, console tokens 401 elsewhere |

*Why.* They check that a real identity provider's tokens match what the services validate. *Trade-offs.* Scripted PKCE is
repeatable but does not drive the console UI. *Not covered.* Browser UI, per-user tenants, CI. *Pending.* CI run id.

#### Phases 11, 13 and 14 at a glance (details and captures: guide T26 to T38)

| Feature | Key result | Pending |
|---|---|---|
| Bedrock adapter (11.1, T26) | `BedrockContractIT` 18, `BedrockGatewayIT` 2 on a fake Converse; CI 43247368682 | live Bedrock |
| Comparison harness (11.9, T27) | `ComparisonHarnessIT` 1, `ComparisonReportTest` 2 | live figures |
| Ledger export (11.12, T28) | `ExportIT` 3, `ExportTenantIsolationIT` 2, `LedgerExportPolicyTest` 14; capture: marker text found 0 times in the object, 403 for a consumer token | live S3 |
| Image, sibling consumer (11.2, 11.8, T29) | nonroot distroless, exit 143 on stop; 3 calls, 3 replays | none |
| Terraform plan, fine-tune dry run (T30) | plan 64 to add (70 with the flag), dry run uploaded nothing | any apply or fine-tune |
| Time to first token (13.1, T31) | `StreamTimingIT` 3; capture 410 ms first token, 1251 ms duration (stub, not latency figures); defect found and fixed | none |
| Sensitivity routing (13.2, T32) | 32 tests in four classes plus the release-blocking `RestrictedNeverReachesPublicModelIT` (6); capture: card to `stub-private`, 422 `SENSITIVITY_BLOCKED` when it could not send, 0 matches of the card in ledger and outbox | none |
| Load test (13.3, T33) | 36003 requests (virtual threads on) and 32826 (off), 0 failed, ledger rows equal requests; one run each, stub only | none |
| Helm on kind (13.4, T34) | ready in 28 s, rollout 58 s, 127 of 127 calls 200, 127 ledger rows; not HA | none |
| Shared rate limiter (13.5, T35) | 3 replicas: 10 x 200 and 20 x 429; fallback counter 12 per replica with Redis stopped | one probe count to be confirmed |
| Advisory judge (14.1, T36) | `JudgeScoringIT` 5, `JudgeIsolationTest` 2; live calibration of 8 items, exact agreement 0.50 | larger set |
| Retrieval harness (14.2, T37) | `RetrievalHarnessTest` 5; self-test uses stand-in embedders, not a model result | the fine-tune |

Not tested live: Bedrock, Terraform `apply`, real SMTP, live S3, any fine-tune. They wait on credentials.

## Honest scope

Read this before quoting anything from this repository.

| Not claimed | Actually true |
|---|---|
| DLP | Pattern-based detection and masking of structured identifiers. Free-form disclosure passes through |
| Prompt injection prevention | Risk signalling, on USER and TOOL turns alike. Containment comes from the gateway running nothing: it forwards a caller's tools and returns tool calls (ADR-24), and executing them is the caller's decision on its own read-only, audited tools |
| Atomic budget reservation | Recoverable dual write — Postgres authoritative, Redis projected, reconciler repairs (ADR-16) |
| Each event delivered once | At-least-once; consumers deduplicate by event id |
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
- **The golden path against a real provider.** CI job `e2e` runs the Playwright golden path against the gateway on the stub
  provider (no key). A run against a real provider is local and costs money (`docs/FEATURE_TESTING_GUIDE.md` §9.8).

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

## License and AI use

View-only license, all rights reserved: see [LICENSE](LICENSE). Use of this repository for AI or ML training, AI-based analysis or reproduction, or inclusion in datasets is not permitted without written permission: see [AI_USE_POLICY.md](AI_USE_POLICY.md).

Canary: `ai-gateway-canary-d55cd71ed1a7467290bf` (a unique marker used to detect copies of this repository; see [AI_USE_POLICY.md](AI_USE_POLICY.md)).

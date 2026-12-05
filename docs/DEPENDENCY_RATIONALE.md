# Dependency Rationale

Verified versions, the date they were verified, and why each choice was made.
A version table with no verification date is decoration.

---

## Baseline decision — recorded 2026-09-20

**Chosen baseline: Spring Boot 3.5.16 + Spring AI 1.1.8.**

This baseline is past open-source end of life. That is a deliberate,
documented choice, not an oversight, and it is recorded here so that neither a
reviewer nor a future maintainer has to guess.

### The facts as verified

| Fact | Detail | Verified |
|---|---|---|
| Spring Boot 3.5 OSS EOL | 2026-06-30 | 2026-09-20 |
| Final Spring Boot 3.5 OSS release | 3.5.16, shipped 2026-06-25 | 2026-09-20 |
| Final Spring AI 1.1 OSS release | 1.1.8, shipped 2026-06-12 | 2026-09-20 |
| Spring AI 1.1.8's own Boot baseline | 3.5.15 | 2026-09-20 |
| Current supported alternative | Spring Boot 4.x + Spring AI 2.x (requires Spring Framework 7, Jackson 3) | 2026-09-20 |

### Why this baseline anyway

The fifteen design documents, all seventeen ADRs, the ledger contract and the
module boundaries were written against the 3.5 / 1.1 API surface. Rebuilding
the design against Boot 4 before writing any code would have delayed the first
governed call without changing a single architectural claim.

### The cost being accepted

- No further OSS security patches will be published for this line.
  Newly disclosed CVEs against Spring Boot 3.5 or Spring AI 1.1 will not be
  fixed upstream.
- The 1.1 line demonstrably took real CVEs while supported — 1.1.7 carried a
  fix for CVE-2026-41863 and 1.1.8 for CVE-2026-47835. That patch path is now
  closed.
- Any production claim made on this baseline would be dishonest. None is made.

### Why the cost is bounded

ADR-13 and ADR-17 put every governance decision in `gateway-core`, which
compiles with no Spring on the classpath. The framework upgrade surface is
therefore confined to `gateway-adapters` and `gateway-api`. That is not a
convenient claim — it is checkable, and the ArchUnit rule that checks it lands
in Phase 1.

### Migration path (not yet executed)

1. `gateway-core` should require no change. If it does, an ADR-17 violation
   has been present and the ArchUnit rule missed it.
2. `gateway-adapters`: Jackson 2 to Jackson 3, Spring AI advisor interface
   re-verification, starter coordinate changes from Boot 4's modularisation.
3. `gateway-api`: Spring Framework 7 baseline, Spring Security 7, removal of
   any Boot 3 deprecations.
4. Re-run the full Phase 0 verification checklist against the new versions.
   The checklist exists precisely so this is a repeatable exercise.

Trigger for executing the migration: a disclosed CVE against this baseline
with no available mitigation, or the project moving beyond portfolio scope.

### Boot 3.5.16 vs Spring AI 1.1.8's declared 3.5.15

Spring AI 1.1.8 was built against Boot 3.5.15; this project pins 3.5.16, one
patch later on the same line. Taken deliberately to get the final OSS patch
set. To be confirmed in the Phase 0 spike — if any incompatibility appears,
drop to 3.5.15 and record it here.

---

## Build structure

| Choice | Reason |
|---|---|
| BOM import, not `spring-boot-starter-parent` inheritance | Parent inheritance applies Spring defaults to every module including `gateway-core`. Importing the BOM manages versions without adding anything to a module that did not ask for it. Directly serves ADR-17. |
| Plugin versions pinned explicitly | No Boot parent to supply them. Unpinned plugin versions make builds non-reproducible. |
| `maven-enforcer-plugin` on Java `[21,22)` | Fails the build on a wrong JDK rather than producing confusing downstream errors. |
| Maven `[3.9.0,)` floor | Wrapper pins the exact version; the floor catches a stray system Maven. |
| Flyway version not pinned | Boot-managed. Pinning a Boot-managed artifact causes subtle incompatibilities on upgrade. |

---

## Phase 0 verification checklist: status

Assumptions the design depended on, and where each was resolved. Rows are dated when the evidence was
committed; the test named is the evidence.

| Item | Status |
|---|---|
| `CallAdvisor` interface shape compiles as written | Verified 2026-11-09, `AdvisorShapeVerificationTest` |
| Streaming advisor interface shape | Verified 2026-11-09, `AdvisorShapeVerificationTest` |
| Both providers return usage metadata | **Partly.** OpenAI verified 2026-11-09 (`OpenAiUsageMetadataIT`, prompt 15 + completion 3 = total 18). Bedrock is not verified and moves to Phase 11. **Stop condition** stays open for it |
| `SELECT ... FOR UPDATE` correct under concurrency | Verified 2026-11-09, `BudgetReservationConcurrencyIT`, with a control that fails without the lock. Built on in Phase 4 (`BudgetStoreIT`) |
| pgvector image starts under Testcontainers | Verified 2026-11-09, `ContainersStartIT` |
| `SET LOCAL hnsw.ef_search` works | Verified 2026-11-09 (Phase 4), `SemanticCacheIT` and `VectorTenantIsolationIT`, on pgvector 0.8.6 |
| Redis Lua executes; behaviour under mid-script connection loss | Verified 2026-11-09, `RedisLuaProjectionIT`: a client timeout does not undo a script the server applied, which is why the projection is versioned |
| Resilience4j aspect order, asserted by a test | Verified 2026-11-09, `ResilienceAspectOrderTest`. Phase 4 does not use the aspects at all (below) |
| JTokkit encodings exist for the initial catalogue | Verified 2026-11-09, `TokenEncodingVerificationTest` |
| Singleton Testcontainers suite completes without stalling the IDE | Verified 2026-11-09: the full suite runs on one Postgres and one Redis container |

Versions for ArchUnit, jqwik, JTokkit and Resilience4j were not pinned at the baseline.
They arrived with the increment that first needed them, each verified against
Maven Central at that moment rather than assumed.

---

## Phase 4 additions: verified 2026-11-09

| Dependency | Version | Scope | Why this, and what was not chosen |
|---|---|---|---|
| Lettuce (`io.lettuce:lettuce-core`) | 6.6.0.RELEASE, from the Boot BOM | compile, adapters | The budget projection and the L2 cache talk to Redis through Lettuce directly. Phase 0 verified Lua and timeout behaviour on exactly this client, so the adapter runs what was verified. Spring Data Redis was not added: its defaults (commands queue while disconnected) are the opposite of what a fail-closed control needs. The connector rejects commands while disconnected, sets an explicit timeout on every command, and connects lazily so an unreachable Redis never stops the application starting |
| Caffeine | 3.2.4, from the Boot BOM | compile, adapters | The L1 cache: bounded, with a TTL. Maintenance runs on the calling thread, so the size bound holds when `put` returns and no background pool is used |
| Resilience4j `circuitbreaker` and `bulkhead` | 2.4.0, pinned in the root pom as before | compile, api | Used through the programmatic API, not annotations and not the Spring Boot starter. An annotation sees an exception type. The breaker here must count by failure classification: a contract failure means the model answered, a timeout means it did not. The starter and AOP stay test-scope, for the Phase 0 aspect-order spike only |
| pgvector (database extension) | 0.8.6, observed in `pgvector/pgvector:pg17` | runtime | Needs 0.8.0 or later for `hnsw.iterative_scan`. Without it a tenant filter inside the vector query loses recall on a crowded neighbourhood (ADR-15, `VectorTenantIsolationIT`) |

Not added: a Redis client library for the sweep (it needs only Postgres), and any embedding library.
Embeddings come from the provider's API through the same client as chat.

---

## Phase 5 and 6 additions

Phase 5 added no dependency: the detectors, masking, rate limiter and egress checks use the JDK, and the TLS
hostname check is the JDK's own. Phase 6 added one, to one module.

| Dependency | Version | Scope | Why this, and what was not chosen |
|---|---|---|---|
| Jackson databind | from the Boot BOM | compile, `gateway-eval` only | The reference datasets are JSON files, and the loader reads them into the same `gateway-core` records the API builds. The module is a CI module and is never packaged into the service, so this does not touch the "core has no library but JTokkit" rule: core's evaluators, scoring and gate are plain Java. A YAML or custom format was not chosen: a dataset file is exactly the body the API accepts, so it can be uploaded with `curl -d @file` |

## Phase 7 additions

No new dependency. Streaming from OpenAI is read with the JDK `HttpClient` already used for egress and Jackson already present,
rather than through Spring AI's `chatCompletionStream`, which returns a Reactor `Flux` over `WebClient`. Reasons: the egress rules
(https, allow-list, no redirects, hostname verification) are built into the JDK client the gateway constructs, the cancellation rule
is "close the connection", which is one `close()` on an `InputStream`, and `CLAUDE.md` forbids adding the reactive stack as a
dependency of the request path. `spring-ai-openai` is still used for the request record (`ChatCompletionRequest`, including
`StreamOptions.INCLUDE_USAGE`), so a change in the wire shape stops compiling instead of silently changing the request.


## Phase 8 additions

| Dependency | Version | Scope | Why this, and what was not chosen |
|---|---|---|---|
| `org.apache.kafka:kafka-clients` | from the Boot BOM | compile in `gateway-adapters` and `usage-aggregator`; test-scope `testcontainers:kafka` | The relay and the consumer need a producer with `acks=all` and idempotence, and a consumer with manual commits. Those are small, explicit uses, and the failure rules (what is retried, what is committed, when to rewind) are the policy, so they are written out rather than hidden behind an annotation. **`spring-kafka` was not chosen**: its listener container would own the commit and retry decisions that `EVENTS.md` section 8 specifies, and `@RetryableTopic` would route failures by exception type, which cannot tell an event's own failure from a database outage. One owner thread per consumer also keeps the non-thread-safe `KafkaConsumer` honest |
| `spring-boot-starter-validation` | from the Boot BOM | compile in `usage-aggregator` | Validated configuration properties and request bodies (ticket pattern, reason code) in the second deployable |
| `apache/kafka:3.9.1` | image, not a library | tests, demo | The official Apache image in KRaft mode: one node, no ZooKeeper. Replication factor 1, so it is a demonstration profile, not a reference for availability |

`usage-aggregator` takes **no gateway module** as a dependency. The shared contract is the fixture in `docs/contracts/`, which both sides' tests read.

## Phase 13 additions: verified 2026-11-13

Nothing is added to the gateway modules. Everything below is test or verification tooling, outside the reactor.

| Tool | Where | Why, and what was not chosen |
|---|---|---|
| `io.gatling.highcharts:gatling-charts-highcharts` 3.16.0, `gatling-maven-plugin` 4.21.12 | `perf/` only, test scope, `perf` profile | The load test (13.3) in Java DSL, so no second language. `perf/` has no parent and is not listed in the root `<modules>`: importing the Spring Boot BOM would pin Netty and Jackson to Boot's versions and break Gatling's own. It shares no code with the gateway. JMeter and k6 were not chosen: an XML plan or a JavaScript runtime adds a language, and Gatling's report gives the percentiles directly |
| Helm v4.3.2, kubeconform v0.8.0 | CI job `helm` (downloaded and checked against the published SHA-256), local `private/tools` | `helm lint --strict` and `kubeconform -strict` over the rendered chart. `kubeval` is unmaintained; `kubectl --dry-run` needs a cluster |
| kind v0.33.0 | local only, `deploy/helm/kind/verify.sh` | A real Kubernetes node in Docker for the 13.4 checks. Images are loaded as single-platform archives because `kind load docker-image` fails on Docker Desktop's containerd image store |
| `curlimages/curl:8.17.0` | kind verification only | The in-cluster client for the rolling-restart and NetworkPolicy checks |

## Phase 10 additions: verified 2026-11-11

Versions come from the Spring Boot 3.5.16 BOM unless stated. Nothing here is added to `gateway-core` (ADR-17).

| Dependency | Scope | Why this, and what was not chosen |
|---|---|---|
| `micrometer-registry-prometheus` | runtime, api and aggregator | The scrape endpoint, served on the management port only. Prometheus pulls; nothing in the gateway pushes metrics, so a metrics backend outage cannot slow a call |
| `micrometer-tracing-bridge-otel` | compile, api | Spring's Observation API produces the spans (server span, `gateway.invocation` and its children) and the bridge hands them to the OpenTelemetry SDK. The OpenTelemetry Java agent was not chosen: it would instrument every library it recognises, including clients whose spans carry URLs and bodies, and the privacy rule is easier to keep with an allow-list of the spans this code creates (`TracePrivacyIT`) |
| `opentelemetry-exporter-otlp`, with `opentelemetry-exporter-sender-jdk` instead of the OkHttp sender | runtime, api | OTLP over HTTP to a collector. The JDK `HttpClient` sender avoids pulling OkHttp and Kotlin's standard library onto the classpath for one exporter. Export is off unless `MANAGEMENT_OTLP_TRACING_ENDPOINT` is set |
| `resilience4j-micrometer` | compile, api | Breaker and bulkhead state as meters (`resilience4j_circuitbreaker_state`), tagged by model name, which is bounded by the catalogue |

**Not added.** No log shipper, no Logback JSON encoder: Spring Boot 3.4+ writes ECS JSON itself
(`logging.structured.format.console: ecs`, `LogFormatTest`). No `opentelemetry-sdk-testing`: the tests record spans with
a small `SpanProcessor` of their own (`RecordedSpans`). No metrics or tracing in `gateway-core`.

**Containers (demonstration only, `deploy/compose.yaml`, pinned tags):** `prom/prometheus:v3.5.0`,
`prom/alertmanager:v0.28.1`, `grafana/grafana:12.4.15`, `otel/opentelemetry-collector-contrib:0.165.0` (its
`redaction` processor is the second privacy layer, after the gateway's own allow-list), `jaegertracing/jaeger:2.23.0`,
`axllent/mailpit:v1.27` (mail capture for 10.8; no real SMTP), `eclipse-temurin:21-jre` (runs the built jars),
`nginx:1.31.2-alpine` (console and the scale-out balancer).

## Phase 11 and 12 additions: verified 2026-11-12

| Dependency | Where | Why | Notes |
|---|---|---|---|
| AWS SDK v2 `bedrockruntime`, `s3` (BOM 2.58.0), `url-connection-client` | `gateway-adapters` | Bedrock Converse adapter and the S3 ledger export sink | Netty, Apache and Apache5 HTTP clients excluded; the SDK's retry is off so the gateway's executor owns retry (ADR-15) |
| `adobe/s3mock:5.2.3` (test image) | export tests | MinIO images could not be pulled here | Echoes the SSE header, does not encrypt |
| Terraform 1.17.2, AWS provider ~> 6.73 | `infra/terraform` | Reference deployment; `validate` and an offline plan only | Never applied from this workstation |
| LangChain4j 1.23.0 | **`ops-agent` repository only** | `AiServices`, `@Tool`, tool-loop limits | Not a dependency of this repository (ADR-18, `CLAUDE.md`) |

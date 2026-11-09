# Java AI Stack Reference — `ai-gateway`

**Purpose.** Project-specific stack decisions, verified API shapes, and the traps that cost time.
This complements the portfolio-wide `JAVA_AI_STACK_REFERENCE.md`; where the two disagree, the
portfolio-wide file is the general reference and this one is what *this* repository actually uses.

**Provenance discipline.** `[OFFICIAL]` = framework docs or Javadoc. `[VERIFIED-CODE]` = observed in
working code. `[TO-VERIFY]` = assumed, not yet confirmed — **must be checked in the Phase 0 spike
before any design depends on it.** Nothing in this file is more certain than its label.

---

## 1. Version verification is a Phase 0 task, not a memory exercise

**The rule this file exists to enforce:** never copy a framework version from memory, from an older
project's `pom.xml`, or from a tutorial. Verify current versions at the start of the project and
record what you verified, with the date.

| Component | Intended | Status | Verify in Phase 0 |
|---|---|---|---|
| Java | 21 | `[VERIFIED-CODE]` — sibling project | Toolchain resolves |
| Spring Boot | 3.5.x | `[TO-VERIFY]` | Current patch on the 3.5 line |
| Spring AI | 1.1.x | `[TO-VERIFY]` | **Advisor API shape changed between majors — confirm before writing one** |
| PostgreSQL | 16 + pgvector | `[VERIFIED-CODE]` | `pgvector/pgvector:pg16` starts under Testcontainers |
| Redis | 7.x | `[TO-VERIFY]` | Lua script support confirmed for the projection path |
| Resilience4j | current | `[TO-VERIFY]` | Spring Boot 3 starter coordinates |
| JTokkit | current | `[TO-VERIFY]` | Encoding registry for the models in the catalogue |
| Testcontainers | current | `[VERIFIED-CODE]` | Singleton container pattern works |
| Flyway | Boot-managed | `[OFFICIAL]` | Do not pin a Boot-managed artifact |

Record the verified versions and date in `DEPENDENCY_RATIONALE.md` once Phase 0 completes. A version
table with no verification date is decoration.

---

## 2. Spring AI — what this project uses, and what it does not

### 2.1 Advisors are a mechanism, not the architecture `[OFFICIAL]`

The current interface shape:

```java
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;

public class LedgerAdvisor implements CallAdvisor {
    private final InvocationRecorder recorder;      // lives in gateway-core, framework-free

    @Override
    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        // delegate — the advisor holds no policy of its own
        return recorder.around(request, chain::nextCall);
    }

    @Override public String getName()  { return "ledger"; }
    @Override public int    getOrder() { return Integer.MAX_VALUE; }   // outermost
}
```

An older shape (`CallAroundAdvisor` / `AdvisedRequest` / `AdvisedResponse`) appears in tutorials and
training material and **will not compile** against current Spring AI. Confirm the current shape in
Phase 0 rather than trusting either this file or a blog post.

**ADR-13 in practice:** the advisor above contains no logic. Governance lives in `InvocationRecorder`
in `gateway-core`, which compiles with no Spring on the classpath and is unit-testable with no
`ChatClient` present. If an advisor in this repository grows a conditional, that is the signal a
policy has leaked out of core.

Streaming has a parallel interface. Do not assume symmetry with `CallAdvisor` — verify it. `[TO-VERIFY]`

**`SimpleLoggerAdvisor` is banned outside local development.** It logs full request and response,
which is precisely the payload this system refuses to log (`PayloadLeakageTest` will catch it, but
it should never get that far).

### 2.2 What this project deliberately does not use from Spring AI

| Feature | Why not |
|---|---|
| `VectorStore` abstraction for the semantic cache | The cache needs tenant filtering **inside** the query plus encrypted columns. A direct pgvector query is clearer and testable; the abstraction would hide the filter placement that the isolation test depends on |
| `QuestionAnswerAdvisor` / RAG advisors | ADR-1 — retrieval is not the gateway's concern |
| Tool / function calling | Out of scope. It is also what keeps the injection-screening limitation honest (THREAT_MODEL §3.6) |
| Chat memory | The gateway is stateless per request; conversation state belongs to the consumer |
| `OpenAiChatModel` (Phase 3) | Its default `RetryTemplate` retries `ResourceAccessException`, which includes a read timeout after send (ADR-12), and it logs the prompt when a response has no choices. The adapter calls `OpenAiApi` directly (ADR-15) |
| Auto-configured `ChatClient` beans | Provider selection is a routing decision made at request time from the catalogue, not a wiring decision made at startup |

That list is itself an interview asset. "Which parts of the framework did you not use, and why" is a
better question than "which did you use", and most candidates cannot answer it.

---

## 3. pgvector

### 3.1 Schema is opt-in `[OFFICIAL]`

Schema initialisation is not automatic and starter artifact names have changed across versions —
verify the current coordinates against official docs rather than copying from an older project.

This project manages the vector table through **Flyway**, not through framework schema
initialisation, because the table carries encrypted columns and tenant constraints the framework
would not create.

### 3.2 Tenant filtering placement is the whole game

```sql
SELECT id, response_ciphertext, 1 - (embedding <=> :q) AS similarity
  FROM semantic_cache_entry
 WHERE tenant_id = :tenantId        -- INSIDE the query, before ordering
   AND task_class = :taskClass
   AND embedding_model = :embeddingModel
   AND expires_at > now()
 ORDER BY embedding <=> :q
 LIMIT 1;
```

Filtering after retrieval — fetching top-k then discarding foreign rows — is a correctness bug, not
a style preference: the k nearest neighbours may all belong to another tenant, returning nothing
when a valid entry existed one position further down. The release-blocking negative test asserts
exactly this case.

### 3.3 HNSW parameters — the Phase 4 experiment

| Parameter | Effect | Cost |
|---|---|---|
| `m` | Edges per node. Higher = better recall | Index size, build time |
| `ef_construction` | Candidate list at build. Higher = better graph | Build time only |
| `ef_search` | Candidate list at query. Higher = better recall | **Query latency** — tunable at runtime |

`ef_search` is the runtime knob and the one to sweep. Produce a recall-versus-p95-latency table on
your own corpus, pick an operating point, and be able to defend it. Published numbers from other
people's corpora are not evidence about yours.

`SET LOCAL hnsw.ef_search = ?;` within the query transaction makes this tunable per query class
rather than per index. `[VERIFIED-CODE]` (Phase 4, pgvector 0.8.6).

### 3.4 What the Phase 4 sweep found `[VERIFIED-CODE]`

Full tables and method in `docs/HNSW_SWEEP.md`. On 10,000 real 1,536-dimension embeddings:

- **`ef_construction` mattered, `m` did not.** Recall on hit-eligible queries reached 0.99 at `ef_search` 10
  with `ef_construction = 200`, against 40 to 80 at 64. `m` of 8, 16 and 32 gave no better recall.
- **Index size did not depend on `m`.** A 6,144-byte vector fills an 8 KB page, so every parameter set was
  81.9 MB.
- **A filter inside an HNSW query needs `hnsw.iterative_scan`** (pgvector 0.8 or later). Without it a
  query returned 4.2 of 10 rows at 10% selectivity and 0.6 at 1%. `SET LOCAL` outside a transaction block
  only warns, so read the setting back: `current_setting('hnsw.iterative_scan', true)` returns NULL, not an
  error, for a setting the session has not seen, where `SHOW` raises.
- **The planner prefers a b-tree and an exact sort for selective filters**, so HNSW matters only for
  partitions large enough that it picks the index.
- **Similarity is not identity.** For requests that differ only in an identifier, an amount or a month, the
  nearest neighbour was a different question for 489 of 500 queries, at every threshold from 0.80 to 0.99.

---

## 4. Token counting — JTokkit

Counts computed before invocation are **estimates specific to one provider's tokeniser**. A count
produced for provider A's encoding is approximately wrong for provider B.

Consequences encoded in the design:

- The pre-call ceiling check uses the encoding for the **selected** model, after routing.
- The budget reservation uses a deliberately conservative estimate — a tenant is briefly under-served rather than over-spent.
- Settlement uses **provider-reported** usage. Where a provider reports none, the row carries `usage_source = ESTIMATED` and the honest label travels with the number forever.
- No invoice-level accuracy is claimed anywhere.

This is a good interview answer because most candidates assume a token is a token.

---

## 5. Resilience4j

Breaker per **provider-model**, not per provider — one deprecated model degrading should not open
the circuit for a healthy sibling on the same provider.

The ordering trap: `@CircuitBreaker`, `@Bulkhead`, `@TimeLimiter` and `@Retry` have a defined
aspect order, and getting it wrong produces retries inside the breaker window or bulkhead slots held
during backoff. Verify the order and assert it with a test. `[TO-VERIFY]`

**Retry must be classification-driven, not annotation-driven.** A declarative `@Retry` retries on
exception type, which cannot distinguish a pre-send connection failure from a post-send timeout —
the exact distinction ADR-12 turns on. Retry logic lives in the executor, driven by
`FailureClassification`, not in an annotation.

### 5.1 What Phase 4 built `[VERIFIED-CODE]`

The breaker and the bulkhead are used through the **programmatic API** (`resilience4j-circuitbreaker`,
`resilience4j-bulkhead`), wrapped around the provider as a decorator. The annotations and the Spring
Boot starter stay test-scope, for the Phase 0 aspect-order spike.

- **Accounting follows the classification, not the exception type.** A timeout or a rate limit counts
  as a failure against the model's breaker. A contract failure does not: the model answered, badly,
  and opening the circuit would not fix that. An annotation cannot make this distinction.
- **A refusal is NOT_SENT.** A full bulkhead or an open circuit throws an exception the decorator itself
  classifies as `NOT_SENT`: nothing left the gateway, so retry and failover are safe.
- **Per model, not per provider.** The registry is keyed by model key. One degrading model does not open
  the circuit for a healthy sibling on the same provider.
- **`FORCED_OPEN` is not `OPEN`.** Resilience4j has both states. A circuit forced open by an operator
  reports `FORCED_OPEN`, so a readiness check that only excludes `OPEN` counts it as healthy. Found by
  `ConcurrencyIsolationIT`; `ModelGuards.accepting` treats both as not accepting.
- **Ordering:** the bulkhead permit is taken first and held only for the call. Retry backoff happens
  outside both, in the executor, so no slot is held while sleeping.

---

## 6. Redis

Two namespaces, different failure semantics:

| Namespace | Purpose | On failure |
|---|---|---|
| `cache:{tenant}:…` | L2 response cache | Fail **open** → `CACHE_DEGRADED` |
| `budget:{tenant}:{window}` | Admission projection | Fail **closed** → `GOVERNANCE_UNAVAILABLE` + not ready |

The projection update is a Lua script for atomicity **within Redis**. That is all it gives you — it
does not extend to Postgres, and any description implying otherwise is the error ADR-16 exists to
correct.

Verified in Phase 0 (`RedisLuaProjectionIT`): Lua runs on Redis 7, and a client timeout does **not**
undo a script the server already applied. Still to check in a deployment target: Lua support
(ElastiCache configurations vary). `[VERIFIED-CODE]` for the local container only.

### 6.1 What Phase 4 built `[VERIFIED-CODE]`

Lettuce is used directly, configured so Redis failing means "fail", not "wait":

| Setting | Why |
|---|---|
| `DisconnectedBehavior.REJECT_COMMANDS` | The default queues commands while disconnected. An outage then becomes a pile of threads waiting on timeouts with outcomes nobody can reason about |
| An explicit timeout on every command | A command with no timeout is a thread held for as long as Redis is slow |
| Lazy connection | The application starts with Redis down, reports not ready, and answers `GOVERNANCE_UNAVAILABLE`. It does not crash-loop |
| Separate connectors for budget and cache | The two namespaces have opposite failure semantics (ADR-3) and may point at different instances, so a cache problem never looks like a governance outage |

The budget projection is a **versioned write**: a Lua script applies a snapshot only if it is for a
later window or a higher version of the same window. Two replicas projecting out of order, or a
retried write whose first attempt timed out but landed (Phase 0), cannot move it backwards.

The cache Redis should run with `save ""` and `appendonly no`, because the cache controls say cached
content is excluded from backups. Code cannot enforce a deployment setting, so a startup check reads
it and warns (`CachePersistenceCheck`). It is advisory, and returns "unknown" where `CONFIG` is
restricted, as on many managed services.

---

## 7. Testcontainers on four cores

```java
public abstract class AbstractIT {
    static final PostgreSQLContainer<?> POSTGRES =
        new PostgreSQLContainer<>(DockerImageName.parse("pgvector/pgvector:pg16")
            .asCompatibleSubstituteFor("postgres"));
    static final GenericContainer<?> REDIS =
        new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    static {                                  // singleton — started once per JVM
        POSTGRES.start();
        REDIS.start();
    }
    // NO @Testcontainers, NO @Container — those manage lifecycle per class
}
```

On a 4-core machine this is mandatory, not stylistic. `@Container` restarts containers per test
class and turns a three-minute suite into twenty.

Use the pgvector image from Phase 1 even though vectors do not arrive until Phase 4 — swapping the
image later means re-verifying every migration.

Phase 4 added Redis to the api test base. Both Redis endpoints point at the one container; a test that
needs one of them broken registers its own `gateway.redis.*-url`.

**Two `@DynamicPropertySource` methods that register the same name do not compose: the base class's
wins.** Found the hard way: `CacheFailOpenIT` overrode `gateway.redis.cache-url` to a dead port, and its
calls kept going to the live Redis, so a fail-open test passed against a healthy cache. Two rules came
out of it. The base class registers the env-style names that `application.yml` reads as placeholders
(`GATEWAY_REDIS_CACHE_URL`), so a subclass's explicit property always wins. Test defaults live in a
profile file (`application-it.yml`), which dynamic properties outrank. And a fail-open test asserts its
own precondition: that the configuration really is the broken one.

---

## 8. Traps worth writing down

| Trap | Consequence | Avoidance |
|---|---|---|
| `spring-boot-starter-webflux` pulled in transitively | Dual-stack conflict; MVC behaviour changes silently | Dependency convergence check in CI |
| Pinning a Boot-managed artifact version | Subtle incompatibilities on upgrade | Let the BOM manage it; pin only what Boot does not |
| `JpaRepository` instead of the marker `Repository` | Inherits tenant-blind `findById`/`findAll` | ArchUnit rule, release-blocking |
| `double` anywhere near money | Rounding drift that only appears in aggregate | ArchUnit rule on cost packages |
| Provider SDK types leaking into `gateway-core` | The framework-free claim becomes false | ArchUnit forbidden-import rule |
| Logging a request object that holds the prompt | Payload leak through an innocuous `toString()` | `PayloadLeakageTest`; no `toString()` on payload-bearing records |
| Metric labelled with `tenantId` | Cardinality explosion as tenants grow | `MetricCardinalityTest` |
| Assuming streaming advisor symmetry | Compile failure late in Phase 7 | Verified in Phase 0 (`AdvisorShapeVerificationTest`); resolved in Phase 7 by not using advisors or Spring AI's streaming call at all, see `DEPENDENCY_RATIONALE.md` |
| A tenant filter in the `WHERE` of an HNSW query | The graph search returns `ef_search` candidates first and the filter then removes the other tenants' rows: a crowded neighbourhood gives a false miss, or fewer rows than asked for | `SET LOCAL hnsw.iterative_scan = strict_order` (pgvector 0.8+); `VectorTenantIsolationIT` fails without it, and `docs/HNSW_SWEEP.md` measures the effect |
| Reading Resilience4j `OPEN` as "the circuit is shut" | `FORCED_OPEN` is a separate state; a circuit held open by an operator still counts as healthy | `ModelGuards.accepting` excludes both |
| Overriding a base class's `@DynamicPropertySource` property in a subclass | The base class's value wins and the override silently does nothing; a fail-open test then passes against a healthy dependency | Env-style placeholders in the base, defaults in a profile file, and an assertion on the precondition |
| Caffeine's default asynchronous maintenance | The size bound is not true when `put` returns, so a bounded-size test is flaky | `executor(Runnable::run)`: maintenance on the calling thread |
| Lettuce's default of queueing commands while disconnected | A Redis outage turns into blocked threads, not a fast failure | `REJECT_COMMANDS` plus a per-command timeout |
| Assuming an `UNLOGGED` table is absent from every backup | It stays out of the WAL, replicas and physical backups, but `pg_dump` includes its rows | `pg_dump --no-unlogged-table-data` for logical dumps |

---

## 9. Phase 0 verification checklist

Every `[TO-VERIFY]` above resolves here, before any design depends on it:

1. Current Spring Boot and Spring AI versions, recorded with the date.
2. `CallAdvisor` interface shape compiles as written.
3. Streaming advisor interface shape.
4. Both candidate providers return usage metadata.
5. pgvector image starts under Testcontainers; `SET LOCAL hnsw.ef_search` works.
6. Redis Lua executes; behaviour under mid-script connection loss.
7. Resilience4j aspect order, asserted by a test.
8. JTokkit encodings exist for every model in the initial catalogue.
9. `SELECT … FOR UPDATE` reservation correct under concurrent load.
10. Singleton Testcontainers suite completes without stalling the IDE.

**Stop conditions:** item 4 failing for either provider means the ledger cannot be built as
designed. Item 9 failing means budget correctness needs re-planning before Phase 4. Neither is a
reason to proceed and hope.

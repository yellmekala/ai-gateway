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
rather than per index. `[TO-VERIFY]`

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

Verify in Phase 0: Lua support in the deployment target (ElastiCache configurations vary), and
behaviour under connection loss mid-script. `[TO-VERIFY]`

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
| Assuming streaming advisor symmetry | Compile failure late in Phase 7 | Verify in Phase 0 |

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

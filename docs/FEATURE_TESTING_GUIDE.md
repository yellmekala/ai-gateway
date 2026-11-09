# Feature Testing Guide

How to exercise every built feature by hand, what to send, what comes back, where the evidence
lands, which automated test proves it, and how to explain it in an interview.

**Updated at the end of every phase.** Covers Phases 1–3. Every response below was captured from a
real local run on 2026-11-09 (stub provider unless stated). Ids, timestamps and checksums will differ
on your machine; status codes, `code` values and ledger shapes will not.

---

## 0. Setup (once)

```bash
# 1. Postgres with pgvector (any free port; 55432 avoids clashing with a local Postgres)
docker run -d --rm --name gw-pg -e POSTGRES_DB=gateway -e POSTGRES_USER=gateway \
  -e POSTGRES_PASSWORD=gateway -p 55432:5432 pgvector/pgvector:pg16

# 2. Build
./mvnw -B -ntp install -DskipTests

# 3. Run with the stub provider (free, deterministic)
GATEWAY_DB_URL=jdbc:postgresql://localhost:55432/gateway \
GATEWAY_JWT_PUBLIC_KEY_LOCATION=file:private/dev-jwt/public.pem \
java -jar gateway-api/target/gateway-api-0.1.0-SNAPSHOT-exec.jar

# 4. Tokens (local only; the key pair is generated into git-ignored private/dev-jwt/)
T=$(bash scripts/dev-token.sh tenant-a)                                   # consumer, tenant-a
TB=$(bash scripts/dev-token.sh tenant-b)                                  # consumer, tenant-b
TP=$(bash scripts/dev-token.sh tenant-a PROMPT_OWNER,GATEWAY_CONSUMER owner-1)
TA=$(bash scripts/dev-token.sh tenant-a PROMPT_ADMIN,GATEWAY_CONSUMER admin-1)

# 5. Look at the evidence
docker exec -it gw-pg psql -U gateway -d gateway
```

Run the script once before starting the app (step 4 creates the key the app trusts in step 3).
Stop with `Ctrl+C` and `docker rm -f gw-pg`.

**Real provider (costs money; ask first).** Add `--spring.profiles.active=real-provider` and load the
key into that shell only: `set -a && . ./.env && set +a`. Never echo it.

**Automated, all phases:** `./mvnw -B -ntp clean install` runs everything with no keys
(core 103, adapters 23 + 41 IT, api 19 + 33 IT at the end of Phase 3).

---

## Phase 1 — Contracts, ledger, idempotency, identity

### 1.1 A governed call writes exactly one ledger row

**Request**
```bash
curl -s -X POST localhost:8080/api/v1/chat -H "Content-Type: application/json" \
  -H "Authorization: Bearer $T" -H "Idempotency-Key: demo-1" \
  -d '{"taskClass":"SUMMARY","messages":[{"role":"USER","content":"Summarise break 42"}]}'
```
**Response — 200**
```json
{"invocationId":"3d2d36d3-…","correlationId":"b52f258f-…","status":"OK",
 "output":"Stub response for a summary request with 1 message(s).",
 "usage":{"inputTokens":3,"outputTokens":9,"source":"PROVIDER_REPORTED"}}
```
**Data written**
```sql
SELECT status, model_key, usage_source, input_tokens, output_tokens, actual_cost_usd,
       pricing_version, execution_certainty, routing_reason
  FROM invocation_ledger WHERE tenant_id = 'tenant-a' ORDER BY created_at;
-- OK | stub-echo | PROVIDER_REPORTED | 3 | 9 | 0.00000000 | stub-0 | EXECUTED | first configured model
SELECT event_type, count(*) FROM outbox_event GROUP BY 1;   -- gateway.call.recorded, one per row
```
No prompt or response text is in either table. Search for it: `SELECT count(*) FROM
invocation_ledger WHERE routing_reason LIKE '%break 42%'` returns 0.

**Proved by:** `LedgerCompletenessTest` (one row per terminal path), `ChatEndpointIT`, `LedgerPersistenceIT`, `OutboxPayloadPrivacyTest`.

**Interview answer.** *"Every call through the gateway ends in exactly one append-only ledger row,
whatever happens: success, replay, failure, unknown outcome. I enforced that with a test that
enumerates every terminal status and fails the build if a new status has no ledger path. The row
carries tokens, cost, pricing version and certainty, never the prompt. Audit evidence that contains
the payload becomes a data-protection liability, so the row holds checksums and bounded metadata."*

### 1.2 Idempotency: replay, conflict, missing key

| Send | Response | Why |
|---|---|---|
| Same key, same body | **200** `"status":"IDEMPOTENT_REPLAY"`, `"replayOf":"3d2d36d3-…"` | Original result returned; the provider is not called again; a new row with cost 0 |
| Same key, different body | **422** `IDEMPOTENCY_KEY_REUSED` | The key is bound to a request hash |
| No `Idempotency-Key` header | **400** `MISSING_HEADER` | Mandatory on a call that costs money |

```bash
# replay: rerun the 1.1 command unchanged
# conflict:
curl -s -X POST localhost:8080/api/v1/chat -H "Content-Type: application/json" \
  -H "Authorization: Bearer $T" -H "Idempotency-Key: demo-1" \
  -d '{"taskClass":"SUMMARY","messages":[{"role":"USER","content":"something else"}]}'
```
```json
{"code":"IDEMPOTENCY_KEY_REUSED","message":"This Idempotency-Key was already used with a different request body.","correlationId":"…","timestamp":"…"}
```
**Data:** `SELECT state FROM idempotency_record WHERE tenant_id='tenant-a'` gives `COMPLETED`. The
replay row: `IDEMPOTENT_REPLAY | stub-echo | … | 0.00000000 | NOT_EXECUTED`.

**Proved by:** `IdempotencyPolicyTest`, `IdempotencyRaceIT` (concurrent same-key requests: one provider call).

**Interview answer.** *"Clients retry on network errors, so the gateway must make a retried request
safe. The first request claims the key in Postgres with a unique constraint, which is also the race
guard: two concurrent requests with the same key produce one provider call, and I have a test that
fires them in parallel. A different body under the same key is a 422, not a silent replay, because
that is a client bug worth surfacing."*

### 1.3 Identity only from the token; cross-tenant is 404

| Send | Response |
|---|---|
| No bearer token | **401** `UNAUTHENTICATED` |
| Body containing `"tenantId":"tenant-b"` | **400** `INVALID_REQUEST`: unknown fields are rejected, not ignored |
| `GET /api/v1/invocations/{id}` as the owning tenant | **200** with the invocation view |
| Same `GET` with tenant-b's token | **404** `NOT_FOUND`, never 403 |

```bash
curl -s localhost:8080/api/v1/invocations/$ID -H "Authorization: Bearer $T"    # 200
curl -s localhost:8080/api/v1/invocations/$ID -H "Authorization: Bearer $TB"   # 404
```
```json
{"invocationId":"3d2d36d3-…","taskClass":"SUMMARY","status":"OK","modelKey":"stub-echo","provider":"STUB",
 "inputTokens":3,"outputTokens":9,"usageSource":"PROVIDER_REPORTED","actualCostUsd":0E-8,
 "executionCertainty":"EXECUTED","gatewayLatencyMs":692,"createdAt":"…"}
{"code":"NOT_FOUND","message":"Invocation not found.","timestamp":"…"}
```
**Proved by:** `TenantIsolationIT` (release-blocking), `ErrorShapeIT`, `RepositoryRulesTest`
(repositories extend the marker `Repository`, so no tenant-blind `findById` exists).

**Interview answer.** *"Tenant identity comes from one place, the validated JWT. A tenant id in a
header, body or path is untrusted even from an internal caller, so the body schema rejects it
outright. Every repository method takes the tenant in its signature, and I banned `JpaRepository`
with ArchUnit because it inherits `findById`, which has no tenant. A cross-tenant read returns 404
rather than 403, because a 403 tells an attacker the id exists."*

### 1.4 Liveness versus readiness

```bash
curl -s localhost:8080/actuator/health/liveness    # {"status":"UP","components":{"livenessState":{"status":"UP"}}}
curl -s localhost:8080/actuator/health/readiness   # {"status":"UP","components":{"db":…,"providers":…,"readinessState":…}}
```
Stop Postgres (`docker stop gw-pg`): readiness goes `DOWN` (503) and liveness stays `UP`.
**Proved by:** `ProbeSeparationIT`.

**Interview answer.** *"Liveness asks whether the process is alive, so it checks nothing external.
If it checked the database, one database blip would restart every pod at once. Readiness asks
whether this replica can serve: database up and at least one eligible model."*

---

## Phase 2 — Prompt registry, template safety, outbox

### 2.1 Register an immutable, checksummed version

```bash
curl -s -X POST localhost:8080/api/v1/prompts -H "Content-Type: application/json" -H "Authorization: Bearer $TP" \
  -d '{"promptId":"recon-summary","userTemplate":"Summarise account {{account}}",
       "variables":[{"name":"account","type":"STRING","required":true,"maxLength":40}]}'
```
**Response — 201**
```json
{"promptId":"recon-summary","version":1,"checksum":"c440f6e4…7124","status":"DRAFT","createdBy":"owner-1","createdAt":"…"}
```
**Data:** `prompt_version` row. Try `UPDATE prompt_version SET user_template='x'` in psql: the
trigger raises. Content cannot change after creation; only `status`, `activated_at` and
`activation_eval_run` can, inside promotion.

### 2.2 Guard rails on authoring

| Send | Response |
|---|---|
| PROMPT_OWNER sends a `systemPrompt` | **403** `SYSTEM_PROMPT_REVIEW_REQUIRED` |
| Template `Hi {{account.toUpperCase()}}` | **400** `TEMPLATE_EXPRESSION_NOT_ALLOWED`: substitution only |
| Chat with an undeclared variable `evil` | **400** `UNKNOWN_VARIABLE`: rejected, not ignored |

```json
{"code":"TEMPLATE_EXPRESSION_NOT_ALLOWED","message":"The placeholder at offset 3 is not a plain variable name. Templates support {{name}} substitution only: no expressions, filters, paths or spaces.","timestamp":"…"}
```

### 2.3 Promotion: checksum-bound, one transaction, one active version

```bash
# wrong checksum
curl -s -X POST localhost:8080/api/v1/prompts/recon-summary/versions/1/promote -H "Content-Type: application/json" \
  -H "Authorization: Bearer $TA" -d '{"candidateChecksum":"000…000","expectedActiveVersion":null}'
# -> 409 {"code":"PROMOTION_CHECKSUM_MISMATCH","message":"The checksum does not match this version. Promote the content you reviewed."}
# right checksum
# -> 200 {"promptId":"recon-summary","activeVersion":1,"action":"PROMOTED"}
```
Then call it:
```bash
curl -s -X POST localhost:8080/api/v1/chat -H "Content-Type: application/json" -H "Authorization: Bearer $T" \
  -H "Idempotency-Key: p-1" -d '{"taskClass":"SUMMARY","prompt":{"promptId":"recon-summary","variables":{"account":"ACC-7"}}}'
# -> 200 "status":"OK"; the ledger row carries prompt_id, prompt_version and resolved_prompt_hash
```
**Data:** `SELECT event_type, count(*) FROM outbox_event GROUP BY 1` gives
`gateway.prompt.promoted 1`, `gateway.prompt.promotion.refused 1`, `gateway.call.recorded n`.

**Proved by:** `PromptImmutabilityIT`, `TemplateSafetyTest`, `PromptRegistryIT`, `PromotionPolicyTest`, `PromotionTransactionIT`,
`OutboxTransactionalIT`.

**Interview answer.** *"Prompts are treated like code releases. A version is immutable and
checksummed, and the database enforces it with a trigger, so an application bug cannot rewrite what
was reviewed. Promotion names the checksum it reviewed, so you cannot promote content you didn't
review. It runs as one locked transaction, with a partial unique index guaranteeing one active
version per tenant. Templates do substitution only: expression evaluation in a template is a
code-injection path, so it is rejected at registration. Every state change writes an outbox event
in the same transaction. That gives at-least-once delivery with consumer deduplication, without a
dual write to a broker."*

---

## Phase 3 — Real provider, cost engine, failure classification

Stub failures are injected by starting the user message with `[[stub:fail=MODE]]`, where MODE is
`NOT_SENT`, `RETRYABLE`, `CONTRACT` or `UNKNOWN`. Add `:model-key` to fail one model only.

### 3.1 Failure classification: what is retried and what is not

| Inject | Response | Ledger row | Retried? |
|---|---|---|---|
| `[[stub:fail=RETRYABLE]]` (a 429) | **503** `RETRYABLE_FAILURE`, "safe to retry with the same Idempotency-Key" | `RETRYABLE_FAILURE`, `NOT_EXECUTED`, cost 0, `routing_reason … attempts=2` | yes, up to `max-attempts` |
| `[[stub:fail=UNKNOWN]]` (timeout after send) | **504** `UNKNOWN_OUTCOME` | `UNKNOWN_OUTCOME`, `UNKNOWN`, **actual cost null**, estimate kept | **never** |
| Same key resubmitted after UNKNOWN | **409** `IDEMPOTENCY_UNKNOWN_OUTCOME` | no new row | refused |
| `[[stub:fail=CONTRACT]]` | **502** `PROVIDER_CONTRACT_FAILURE` | `EXECUTED`, `ESTIMATED` usage at the worst case (max output) | no |

```bash
curl -s -X POST localhost:8080/api/v1/chat -H "Content-Type: application/json" -H "Authorization: Bearer $T" \
  -H "Idempotency-Key: f2" -d '{"taskClass":"SUMMARY","messages":[{"role":"USER","content":"[[stub:fail=UNKNOWN]] hi"}]}'
```
```json
{"code":"UNKNOWN_OUTCOME","message":"The provider did not answer in time after the request was sent. It may have processed it, so the gateway will not retry. Check this invocation before resubmitting.","correlationId":"…","invocationId":"c607845d-…","timestamp":"…"}
```
```sql
SELECT status, actual_cost_usd, estimated_cost_usd, execution_certainty FROM invocation_ledger
 WHERE status = 'UNKNOWN_OUTCOME';
-- UNKNOWN_OUTCOME | (null) | 0.00000000 | UNKNOWN
SELECT state FROM idempotency_record WHERE idempotency_key = 'f2';   -- UNKNOWN_OUTCOME (key held)
```

**Proved by:** `FailureClassificationTest`, and **`UnknownOutcomeIT` (release-blocking)**. That test
runs the whole app against a local fake OpenAI that accepts the request and answers too late, with 3
attempts allowed. It asserts the fake received exactly **one** request. The contrast case shows a
503 retried and succeeding, so the retry machinery is live.

```bash
./mvnw -B -ntp -pl gateway-api verify -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=UnknownOutcomeIT
```

**Interview answer (the key one in this project).** *"The dangerous failure in an LLM gateway is a
timeout after the request was sent. The provider may have run it and billed you, so retrying
automatically charges the tenant twice for one logical call. I classify every failure by execution
certainty: not sent, executed, or unknown. Only provably-not-executed failures retry. A post-send
timeout is recorded as UNKNOWN_OUTCOME with a null actual cost rather than zero, because unknown is
not zero. The idempotency key is held, so a resubmission gets a 409 instead of a second send. I also
found that Spring AI's `OpenAiChatModel` retries `ResourceAccessException`, and a read timeout is one,
up to ten times by default. So I call the lower-level `OpenAiApi` directly, pin that hazard with a
test, and drive retry from the classification, not a `@Retry` annotation, which can only see the
exception type."*

### 3.2 Cost engine and usage provenance

Rules: `BigDecimal` only, so an ArchUnit rule bans `double` and `float` in money packages. Input,
cached-input and output are priced separately, per 1k tokens. The result is rounded once at the end,
scale 8, HALF_EVEN.

| Outcome | `usage_source` | `actual_cost_usd` |
|---|---|---|
| Executed, provider reported usage | `PROVIDER_REPORTED` | priced from reported tokens |
| Executed, no usage reported | `ESTIMATED` | priced from the estimate, and labelled as one |
| Not executed | `ESTIMATED` | `0` |
| Unknown | `ESTIMATED` | `null`, with the estimate kept on the row |

Every row with a chosen model carries `pricing_version` and `region`. Prices are immutable: a trigger
on `price_entry` rejects `UPDATE` and `DELETE`, so a price change is a new version.

**Proved by:** `CostArithmeticTest`, `UsageProvenanceTest`, `CatalogueTest`, `CatalogueIT`.

**Interview answer.** *"Cost is money, so no floating point anywhere near it, enforced by ArchUnit,
not by convention. I round once at the end, because rounding per component drifts in aggregate.
Every number carries its provenance: provider-reported or estimated, plus the pricing version in
force. Finance can re-derive any figure, and a price change never rewrites history."*

### 3.3 Routing from the catalogue

The operator configures a preference list (`gateway.routing.models`). The first eligible model wins.
Eligible means: in the catalogue, not retired, has the CHAT capability, provider wired, a known token
encoding, a price in force, and the request fits the context window. If no model is eligible, the
call gets **503** `NO_ELIGIBLE_MODEL` with a ledger row, and readiness goes `DOWN`. Consumers never
choose a model.

**Interview answer.** *"Model choice is a request-time decision from a catalogue, not startup wiring.
That is why I don't auto-configure a `ChatClient` per provider. Retiring a model is a data change,
and a model with no price in force is ineligible, so we can never run a call we can't cost."*

### 3.4 Live run against the real provider (3.8, costs money)

```bash
set -a && . ./.env && set +a
./mvnw -B -ntp -pl gateway-api verify -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false \
       -Dit.test=LiveRunIT -Dit.excludedGroups=none
```
**Data sent:** six fixed questions, `temperature 0`, `maxOutputTokens 40`, through `POST /api/v1/chat`.
**Result (from the ledger):** 6/6 `OK` and `PROVIDER_REPORTED`; 178 input and 19 output tokens;
attributed cost 0.00003810 USD; the pre-call estimate was about 4.5 × that. Property assertions 5/6,
hand score 6/6. Full figures are in `LIVE_RUN_REPORT.md`.

**Interview answer.** *"CI never needs a key. Every provider test runs against a local fake HTTP
server, and the live run is an opt-in tagged test. When I ran it, I took every figure from my own
ledger, not the provider dashboard. That showed the estimate is deliberately conservative, because
it reserves the full output allowance. It also showed why a substring assertion is a regression
floor and not a quality judge: a correct paraphrase failed it."*

---

## Phase 4 — Cache, budget reservation, resilience, semantic cache

Start the app as in section 0, plus two Redis containers (separate, so the two outages are separate)
and the semantic opt-in for one tenant:
`--gateway.redis.budget-url=redis://localhost:56379 --gateway.redis.cache-url=redis://localhost:56380
--gateway.cache.semantic.opt-ins[tenant-a]=SUMMARY,CLASSIFICATION --gateway.cache.semantic.thresholds[tenant-a]=0.90`.
Captures below are real output from the stub provider. Scripts: `private/scratch/demo4a.sh`, `demo4b.sh`,
`demo4c.sh` (git-ignored).

### 4.1 Exact cache: miss, hit, and a different setting is a different key

Same body twice, then the same body with `temperature 0.7`:

```json
{"status":"OK","output":"Stub response …","usage":{"inputTokens":3,"outputTokens":9,"source":"PROVIDER_REPORTED"}}
{"status":"CACHE_HIT_EXACT","output":"Stub response …","cache":"L1"}
{"status":"OK", …}
```
```sql
SELECT status, cache_tier, actual_cost_usd, reservation_id IS NOT NULL AS reserved FROM invocation_ledger …;
-- OK              |    | 0.00000000 | t
-- CACHE_HIT_EXACT | L1 | 0.00000000 | f      <- no reservation, no provider call
-- OK              |    | 0.00000000 | t      <- different temperature, different key
SELECT count(*) FROM budget_reservation …;     -- 2, not 3
```
**Proved by:** `CacheKeyCompletenessTest` (6, fails if a request field is missing from the key),
`CacheControlsIT`, `L1CacheIT`, `ReservationSequenceIT`.

**Interview answer.** *"The cache key is a hash of everything that changes the answer: tenant, model,
prompt version, messages and settings. A test enumerates the request fields so a new field that is not
in the key fails the build. A hit writes a ledger row with no reservation, because no capacity was
used. Caches are the one place I store raw payload, so they are encrypted with AES-256-GCM using the
cache key as additional authenticated data, short-lived, tenant-namespaced and purgeable."*

### 4.2 Budget: eligibility, reservation, exhaustion

Operator sets a 60-token limit, then the tenant calls until it runs out:

```bash
curl -s -X PUT localhost:8080/api/v1/admin/budgets/tenant-b -H "Authorization: Bearer $OP" \
  -H "Content-Type: application/json" -d '{"tokenLimit":60,"windowSeconds":86400,"enforcement":"HARD_STOP"}'
```
Calls 0 to 3 returned 200. Call 4:
```
HTTP 429   Retry-After: 56337
{"code":"BUDGET_BLOCKED","message":"This tenant's budget for the current window is used up. It resets at 2026-11-10T00:00:00Z.", …}
```
Operator view afterwards: `settledTokens 44, reservedTokens 0, availableTokens 16`. A consumer token on
the admin endpoint gets **403**. The change is audited: `BUDGET_LIMIT_CHANGED | tenant-b | {"tokenLimit": 60 …}`.

**Proved by:** `BudgetArithmeticTest` (11), `BudgetStoreIT` (7), `ReservationOrderingTest` (4),
`ReservationSequenceIT` (4).

**Interview answer.** *"Availability is limit minus settled minus active reservations. Reservations
protect capacity; they are not billed usage, so they are separate columns. Eligibility is checked
before the cache, so an exhausted tenant is refused even for something cached. The reservation is taken
only after a cache miss, immediately before the provider call. The refusal carries `Retry-After` and
the reset time."*

### 4.3 The recoverable dual write, and why it fails closed

Sequence: Postgres `FOR UPDATE` and commit, then a synchronous Redis projection, and only then the
provider call. There is no transaction across the two stores, so the design is built to recover rather
than to pretend. Stop the budget Redis and call:

```
HTTP 503  {"code":"GOVERNANCE_UNAVAILABLE","message":"The budget control is unavailable, so the call was not made. Nothing was sent; retry later with the same Idempotency-Key.", …}
readiness: {"status":"DOWN","components":{"budget":{"status":"DOWN"}, …}}   HTTP 503
```
```sql
-- GOVERNANCE_UNAVAILABLE | NOT_EXECUTED | (no latency) | 0.00000000 | governance unavailable: budget projection unreachable
SELECT count(*) FROM budget_reservation WHERE idempotency_key = 'g1-…';    -- 0 (released, none left behind)
```
After restarting Redis, readiness returns to 200 and **the same Idempotency-Key is accepted**: it returned
`OK`. **Proved by:** `ProjectionFailureIT` (3), `RedisConnectorTest` (2).

**Interview answer.** *"Postgres is authoritative, Redis is a fast projection. Redis cannot be in the
same transaction, so I commit first and project second, and I call the provider only after the
projection succeeded. If the projection fails the provider is never called and the tenant gets a typed
503 that is safe to retry. Budget fails closed because the alternative is unbounded spend."*

### 4.4 Cache Redis down fails open

With the cache Redis stopped, three calls all succeeded. The ledger shows `cache_tier = DEGRADED` for the
two provider calls. The repeat was a `CACHE_HIT_EXACT` from `L1`, the in-process cache, so a Redis outage
costs the shared tier but not the local one. Readiness stayed `UP`: the cache is not a readiness
dependency.

**Proved by:** `CacheFailOpenIT` (3). **Interview answer.** *"Redis down is handled opposite ways for the two roles.
The cache is an optimisation, so it fails open and the response says `DEGRADED`. The budget is control,
so it fails closed. I kept them deliberately inconsistent, because they are different kinds of thing."*

### 4.5 Reservation stranded by a crash: held, never guessed

Start a 15-second call, kill the app mid-flight, restart with short reconciler timings:

```sql
-- while in flight:  RESERVED | projected_to_cache = t | estimated_tokens 4114 ; idempotency IN_PROGRESS ; ledger rows 0
-- after restart:
SELECT action, actor, details->>'reason' FROM audit_event WHERE tenant_id = 'tenant-crash' ORDER BY created_at;
-- BUDGET_RESERVATION_STRANDED        | system:reconciler | expired after the gate with no settlement; outcome unknown, capacity held
-- BUDGET_UNKNOWN_SETTLED_AT_ESTIMATE | system:reconciler | unknown outcome past its policy window; settled at the estimate
SELECT state FROM idempotency_record …;   -- UNKNOWN_OUTCOME
```
Resubmitting the same key gives **409** `IDEMPOTENCY_UNKNOWN_OUTCOME`. After the policy window the
reservation is `SETTLED` at the estimate (4114 tokens), and the budget view shows `reservedTokens 0,
settledTokens 4114`. In this capture the window had already elapsed before I looked, so both audit rows
are visible together.

**Proved by:** `ReconciliationIT` (4). **Interview answer.** *"If the process dies after the gate and
before settlement, I do not know whether the provider ran. Releasing the reservation would give the
capacity back for a call that may have been billed. So the reconciler holds it, marks the idempotency
claim unknown, writes an audit row, and refuses a resubmission with 409. Only after a configured policy
window does it settle at the estimate, and the audit trail says so."*

### 4.6 Resilience: breaker, failover, bulkhead, per-tenant cap

Six calls that fail on `stub-echo` with a retryable error all returned `FALLBACK_OK` from `stub-echo-b`.
After five failures the circuit opened, and the next calls are routed with reason
`fallback from stub-echo (NOT_SENT: CIRCUIT_OPEN)`. Readiness stays `UP`, because one eligible model is
enough. **Proved by:** `ConcurrencyIsolationIT` (3), `OverloadResponseTest` (3). It exposed a real bug:
readiness treated `FORCED_OPEN` as healthy, and the fix was `ModelGuards.accepting()`.

**Interview answer.** *"Retry and failover are driven by the failure classification, only for not-sent
and explicitly retryable failures. A post-send timeout is never failed over. Resilience4j is used
programmatically, per model, so one slow model cannot take the others down, and a per-tenant concurrency
cap stops one tenant using every slot."*

### 4.7 Semantic cache: opt-in, tenant-filtered, class-restricted

Tenant A is opted in for SUMMARY. A near-duplicate of an earlier request returned
`CACHE_HIT_SEMANTIC`. The same shape for CLASSIFICATION returned `OK` twice: it is never served
semantically. Tenant C asked the identical text and got `OK`, so there is no cross-tenant hit. In
`semantic_cache_entry` the request bytes begin with `01` plus the IV, which is ciphertext, not text.

**Proved by:** `SemanticCacheIT` (5), `VectorTenantIsolationIT` (3, release-blocking),
`SemanticCacheProhibitionTest` (6), `SemanticCacheEndpointIT` (4).

**Interview answer.** *"Embeddings weigh wording over identity, so I made the semantic cache opt-in per
tenant and task class, and prohibited it in code for classification, extraction and reasoning. The
tenant filter is inside the vector SQL before the ORDER BY, never a post-filter. The table is UNLOGGED,
so it is not in the WAL or physical backups. Registry prompts never consult it, because a template with
variables is exactly the case where near-identical requests are different questions."*

### 4.8 HNSW sweep: a measured choice, and a measured reason for opt-in

Full method and tables: `docs/HNSW_SWEEP.md`. On 10,000 real 1,536-dimension embeddings,
`ef_construction` mattered and `m` did not, so the index is `m = 16, ef_construction = 200` with
`hnsw.ef_search = 40` per lookup. A filter inside an HNSW query needs `hnsw.iterative_scan`: without it a
query returned 4.2 of 10 rows at 10% selectivity. Every lookup sets it and reads it back. On templated
requests the nearest stored request was a different question for 489 of 500 queries, at every threshold
from 0.80 to 0.99. The corpus is synthetic and templated, so this shows why the cache is opt-in, not how
free-text traffic behaves. Embedding cost: 182,984 tokens, about $0.0037 at list price.

**Proved by:** `HnswSweepSmokeIT` (1, in CI), `SweepCorpusTest` (2); the full sweep is opt-in
(`-Dit.excludedGroups=none`).

**Interview answer.** *"I closed my own HNSW tuning gap with a measurement. The result I am proudest of is
the negative one: no similarity threshold separates a paraphrase from a different question when requests
differ by an identifier or an amount. So I kept the cache opt-in and measured why."*

### 4.9 Purge

```bash
curl -s -X DELETE localhost:8080/api/v1/admin/cache/tenant-a -H "Authorization: Bearer $OP"
# {"tenantId":"tenant-a","exactEntriesRemoved":5,"semanticEntriesRemoved":3}
```
The next identical call was a miss (`OK`), and the audit row is `CACHE_PURGED | tenant-a`.
**Proved by:** `CacheControlsIT` (11). **Interview answer.** *"Purgeable is one of the cache controls, and it
is audited. It is per tenant and covers both tiers."*

### 4.10 Ledger completeness

`LedgerCompletenessTest` now has 27 cases, including cache hits, governance-unavailable and the budget
block. Adding a status without a row in `FLOWS.md` §10 and a case here fails the build.

---

## Defects found while writing this guide

- **The packaged jar did not start** (snakeyaml missing from the runtime classpath).
  `gateway-api/pom.xml` declared `spring-boot-starter` at `test` scope, and Maven's
  nearest-declaration-wins rule demoted the whole starter out of the jar. The tests passed because
  they run on the test classpath. Fixed by removing the declaration. Lesson: test the artifact you
  ship, not only the test classpath.

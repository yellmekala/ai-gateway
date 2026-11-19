# Flows

Behaviour, path by path. Structure lives in [ARCHITECTURE.md](ARCHITECTURE.md); tables in
[SCHEMA_DESIGN.md](SCHEMA_DESIGN.md); decisions in [SYSTEM_DESIGN.md](SYSTEM_DESIGN.md).

Each flow below states its terminal ledger status. **Every path ends in exactly one ledger row** —
that invariant is what makes the audit story true, and these diagrams are where it is checked.

---

## 1. Happy path — governed completion

```mermaid
sequenceDiagram
    autonumber
    participant C as Consumer
    participant A as gateway-api
    participant PG as Postgres
    participant R as Redis
    participant P as Provider

    C->>A: POST /v1/chat + JWT + Idempotency-Key
    A->>A: validate JWT (iss, aud, exp, skew, alg) → TenantContext
    A->>PG: INSERT idempotency_record (IN_PROGRESS)
    A->>A: per-tenant rate limit (before any write)
    A->>PG: SELECT active prompt_template
    A->>A: validate variables · render · checksum resolved prompt
    A->>A: classify injection risk on the text as sent → allow
    A->>A: mask structured identifiers (cache and provider see only this)
    A->>PG: read budget availability (eligibility only)
    A->>R: exact cache lookup → miss
    A->>PG: select eligible models by capability
    Note over A,PG: RESERVE
    A->>PG: BEGIN · SELECT budget_window_usage FOR UPDATE
    A->>PG: INSERT budget_reservation (RESERVED) · UPDATE active_reserved · COMMIT
    A->>R: project reservation → ok
    A->>PG: UPDATE reservation SET projected_to_cache = TRUE
    A->>P: provider call (timeout · bulkhead · breaker)
    P-->>A: completion + usage
    Note over A,PG: SETTLE
    A->>PG: BEGIN · reservation → SETTLED · usage moved to settled_*<br/>INSERT invocation_ledger (OK) · INSERT outbox_event<br/>INSERT security_audit (type, count — no values) · COMMIT
    A->>R: project settlement · write cache entry
    A->>PG: idempotency_record → COMPLETED
    A-->>C: 200 + usage metadata + correlationId
```

**Terminal status:** `OK`. Note the two distinct transactions — reserve and settle — with the
provider call between them. Nothing spans a provider call inside a database transaction; holding a
row lock across an external network call would serialise the tenant behind the slowest model.

---

## 2. Cache hit — no reservation is ever taken

```mermaid
sequenceDiagram
    autonumber
    participant C as Consumer
    participant A as gateway-api
    participant PG as Postgres
    participant R as Redis

    C->>A: POST /v1/chat
    A->>PG: idempotency claim (IN_PROGRESS)
    A->>A: risk · mask · resolve prompt · checksum
    A->>PG: budget ELIGIBILITY read
    alt over hard limit
        A->>PG: INSERT ledger (BUDGET_BLOCKED)
        A-->>C: 429 + reset metadata
    else within limit
        A->>R: exact cache lookup → HIT
        A->>PG: INSERT ledger (CACHE_HIT_EXACT, 0 provider tokens)
        A->>PG: idempotency_record → COMPLETED
        A-->>C: 200 (cached)
    end
```

**Terminal status:** `CACHE_HIT_EXACT` or `BUDGET_BLOCKED`.

Two properties worth defending in an interview:

- **Eligibility is checked before the cache**, so a tenant over a hard limit is told so even when the answer was free. Quota is never silently elastic for cached traffic.
- **No reservation is taken on the hit path.** An earlier design reserved before the cache and released on a hit — pointless write amplification and a race window for a request that spends nothing.

---

## 3. Governance unavailable — the projection fails

```mermaid
sequenceDiagram
    autonumber
    participant A as gateway-api
    participant PG as Postgres
    participant R as Redis
    participant RC as Reconciler

    A->>PG: BEGIN · FOR UPDATE · INSERT reservation · COMMIT
    A->>R: project reservation
    R--xA: timeout / connection refused
    A->>PG: INSERT ledger (GOVERNANCE_UNAVAILABLE, certainty NOT_EXECUTED)
    A-->>A: readiness probe → NOT READY
    Note over A: provider is NEVER called
    RC->>PG: find RESERVED · projected_to_cache = FALSE · past grace
    RC->>PG: reservation → RELEASED · active_reserved decremented
```

**Terminal status:** `GOVERNANCE_UNAVAILABLE`.

This is the flow ADR-16 exists for. The reservation committed in Postgres but the admission
projection did not land, so the system does not know that concurrent replicas will see the
consumption. Rather than spend against an unprojected reservation, it refuses, goes unready, and
lets the reconciler release the row. Correctness is preserved; availability pays, deliberately.

---

## 4. Provider failure — safe failover versus unknown outcome

```mermaid
flowchart TD
    call[Provider call] --> cls{Classify failure<br/>+ ExecutionCertainty}
    cls -- DNS/TLS/refused/breaker open<br/>NOT_EXECUTED --> ns[NOT_SENT]
    cls -- 429 / retryable 5xx<br/>NOT_EXECUTED --> rf[RETRYABLE_FAILURE]
    cls -- schema / contract invalid<br/>EXECUTED --> pcf[PROVIDER_CONTRACT_FAILURE]
    cls -- timeout after bytes sent<br/>UNKNOWN --> unk[UNKNOWN_OUTCOME]
    ns --> fb{Fallback candidate<br/>eligible?}
    rf --> fb
    fb -- yes --> call2[Second provider call]
    fb -- no --> led[Ledger row]
    call2 -- success --> settle[Settle · ledger FALLBACK_OK]
    call2 -- fails --> led
    pcf --> rel[Release reservation] --> led
    unk --> hold[Reservation HELD at UNKNOWN_OUTCOME<br/>NO retry · NO failover]
    hold --> led
    led --> resp[Typed error to caller]
```

**The load-bearing branch is the rightmost one.** A timeout after transmission cannot be
distinguished from a slow success. Failing over there charges the tenant twice for one logical call
and may produce two side effects in whatever the consumer drives from the response. The gateway
returns a typed error, holds the reservation, and lets the caller decide using its idempotency key.

`PROVIDER_CONTRACT_FAILURE` releases the reservation because the call demonstrably executed and
returned — the spend is known and settled at actual usage, and no capacity needs holding.

---

## 5. Idempotent replay and concurrent-key race

```mermaid
sequenceDiagram
    autonumber
    participant C1 as Consumer (first)
    participant C2 as Consumer (retry)
    participant A as gateway-api
    participant PG as Postgres

    C1->>A: POST /v1/chat (key K)
    A->>PG: INSERT idempotency_record (K, IN_PROGRESS) → ok
    par first request proceeds
        A->>A: full pipeline · provider call
    and retry arrives mid-flight
        C2->>A: POST /v1/chat (key K)
        A->>PG: INSERT (K) → unique violation
        A->>PG: SELECT existing row
        alt state IN_PROGRESS, fingerprint matches
            A-->>C2: 409 IDEMPOTENCY_IN_PROGRESS
        else state COMPLETED, fingerprint matches
            A->>PG: INSERT ledger (IDEMPOTENT_REPLAY)
            A-->>C2: 200 stored outcome
        else fingerprint differs
            A-->>C2: 422 key reuse with different body
        end
    end
    A->>PG: first request → COMPLETED
```

**Terminal statuses:** `OK` for the first, `IDEMPOTENT_REPLAY` for a completed replay, nothing
chargeable for a 409 or 422.

The unique constraint is the concurrency control — not application-level locking, not a check-then-
insert, both of which race. The `422` branch matters: silently accepting a reused key with different
content would return the wrong answer to a client that made a mistake.

---

## 6. Prompt promotion

```mermaid
sequenceDiagram
    autonumber
    participant O as Prompt owner
    participant A as gateway-api
    participant E as gateway-eval
    participant PG as Postgres

    O->>A: POST /prompts (v3, DRAFT)
    A->>A: validate variable schema · reject expressions
    A->>PG: INSERT prompt_template (immutable, checksum)
    O->>A: PUT /prompts/{id}/eval-datasets/N (synthetic cases, immutable)
    O->>A: POST /prompts/{id}/versions/3/evaluate {datasetVersion}
    A->>A: one governed call per case (masked, budgeted, ledgered, cache bypassed)
    A->>A: deterministic assertions · weighted score · configured threshold
    A->>PG: INSERT eval_run (candidate_checksum, score, promotion_allowed) + audit
    O->>A: POST /prompts/{id}/versions/3/promote {candidateChecksum, evalRunId}
    A->>PG: BEGIN
    A->>PG: SELECT every version of the prompt FOR UPDATE
    A->>PG: verify caller checksum == v3.checksum
    A->>PG: read eval_run (this tenant); verify same prompt+version, run checksum == v3.checksum, promotion_allowed
    Note over A,PG: a rollback to a once-active version skips the run check
    alt all checks pass
        A->>PG: v2 → ROLLED_BACK · v3 → ACTIVE (activation_eval_run) · INSERT audit_event + outbox · COMMIT
        A-->>O: 200 promoted
    else any check fails
        A->>PG: ROLLBACK
        A-->>O: 409 PROMOTION_EVAL_* (EVAL_NOT_PERMITTED lists the failing cases: keys and reason codes, no output)
    end
```

The checksum comparison is the anti-drift control: you cannot evaluate one artifact and promote
another. A provider outage during a run is not evidence about the candidate: the run aborts with
`503 EVAL_INCOMPLETE` and no score is stored. Concurrent promotions serialise on the `FOR UPDATE`, and the partial unique index on
`status = 'ACTIVE'` means even a defect in this code cannot produce two active versions.

---

## 7. Streaming with disconnect

```mermaid
sequenceDiagram
    autonumber
    participant C as Consumer
    participant A as gateway-api
    participant P as Provider
    participant PG as Postgres

    C->>A: POST /api/v1/chat/stream (Idempotency-Key)
    A->>PG: claim key · screen · route (needs STREAMING) · eligibility · reserve (as flow 1; no cache step)
    Note over A: every refusal up to here is an ordinary JSON error
    A->>P: stream request (usage requested)
    A-->>C: 200 text/event-stream · event routed
    loop provider chunks
        P-->>A: chunk (provider thread)
        A->>A: bounded buffer, a full buffer for too long ends the stream as OVERRUN
        A-->>C: event token (writer thread) · keep-alive comment when quiet
    end
    alt client disconnects
        C--xA: a write fails, or the container reports it
        A->>P: cancel: close the connection
        A->>PG: ledger PARTIAL_STREAM · reservation settled at reported usage, else ESTIMATED
        Note over A,PG: no chunk yet → UNKNOWN_OUTCOME, reservation held, no actual cost
    else completes
        P-->>A: last chunk with usage, then the terminator
        A->>PG: ledger OK · reservation settled
        A-->>C: event completed (the ledger row already exists)
    end
```

**Events** (`text/event-stream`): `routed {correlationId, model}` · `token {text}` (the only event that carries output) ·
`completed {invocationId, correlationId, status, usage}` · `error {code, message, invocationId, status, usage}`. A line
starting with a colon is a keep-alive comment. A client that has gone receives neither `completed` nor `error`.

**Two threads, one bounded buffer.** A virtual thread reads the provider; the request thread's executor writes to the
client. They share a fixed number of slots. A producer that finds the buffer full waits a bounded time and then ends the
stream as an `OVERRUN` rather than letting a slow client turn into heap growth. The text held for settlement is capped
too. A quiet provider does not hide a vanished client: the writer wakes on the heartbeat interval and writes.

**First terminal wins.** A disconnect, an overrun, the deadline and a provider failure can fire within microseconds of
each other. The lifecycle records the first and tells the rest they lost, so the ledger row is written once, from one cause.
A client that leaves while a finished stream is still being delivered is a disconnect, with the usage the provider already
reported, not a clean completion nobody received.

**How each end settles** (`StreamSettlement`, asserted by `StreamLifecycleTest`):

| End | Chunks received | Ledger status | Certainty | Reservation | Idempotency key |
|---|---|---|---|---|---|
| provider finished, all delivered | any | `OK` | executed | settled at reported usage, else `ESTIMATED` | completed |
| client gone, overrun, or deadline | at least 1 | `PARTIAL_STREAM` | executed | settled at reported usage, else `ESTIMATED` | held (unknown) |
| client gone, overrun, or deadline | 0 | `UNKNOWN_OUTCOME` | unknown | held, no actual cost | held (unknown) |
| provider failed | at least 1 | `PARTIAL_STREAM` | executed | settled as above | held (unknown) |
| provider failed | 0 | the adapter's classification | per classification | released if nothing was sent | per classification |
| client gone before the stream started | 0 | `NOT_SENT` | not executed | released | released |

**Not retried, not failed over.** Once the provider has been asked, a stream is never re-sent and never moved to another
model; failover needs a clean "nothing happened". A client that wants to try again after `PARTIAL_STREAM` uses a new key,
knowingly, because the first answer was partly delivered and paid for.

A client disconnecting does not un-spend what the provider already generated. Settlement uses reported usage where there
is any and is labelled `ESTIMATED` where there is none: the honest label rather than a plausible number. The estimate is
of the text the gateway received, under the selected model's encoding, plus the pre-call input estimate. Detection of a
disconnect is a failed write or a failed keep-alive, so it is not instantaneous.

---

## 8. Outbox relay and aggregation

```mermaid
sequenceDiagram
    autonumber
    participant A as gateway-api
    participant PG as Postgres
    participant K as Kafka
    participant G as usage-aggregator

    Note over A,PG: ledger row + outbox row in ONE transaction
    A->>PG: COMMIT
    loop relay, every replica
        A->>PG: SELECT ... WHERE published_at IS NULL<br/>FOR UPDATE SKIP LOCKED
        A->>K: publish (at-least-once)
        alt published
            A->>PG: SET published_at = now()
        else failed
            A->>PG: publish_attempts += 1, last_error
            Note over A,PG: attempts >= threshold → poison,<br/>alert with named owner, no silent drop
        end
    end
    K->>G: consume
    G->>G: dedupe by event id (idempotent)
    G->>G: upsert rollup bucket
```

Delivery is **at-least-once**, with consumer-side deduplication. Duplicate delivery is expected and handled by
event id. Retention deletes published rows only after a replay
window, so a consumer that failed after acknowledgement can still be replayed.

**As built (Phase 8).** The consumer is one thread with a manual-commit client and commits an offset only after the
record is handled. Three outcomes for a record that fails:

| Failure | What happens | Offset |
|---|---|---|
| Poison: not JSON, schema newer than supported, missing or malformed field, key disagrees with the envelope tenant | Record parked on `gateway.calls.v1.dlq` with the reason in headers; alert on the first entry | committed |
| The event's own failure (for example a number the rollup column cannot hold) | Retried within the budget, then parked as `PROCESSING_FAILED:<Exception>` | committed after parking |
| Environment (database or transaction unavailable, DLQ broker unreachable) | Nothing parked; the consumer rewinds to the first unhandled record and retries with capped backoff, without limit | not committed |

A parked record leaves only by a two-person decision (`EVENTS.md` 9.1). With the aggregator stopped, the gateway's
serving path and ledger are unchanged and events wait on the topic; on restart the rollups catch up.

---

## 9. Reconciliation

```mermaid
flowchart TD
    start[Scheduled reconciler] --> q1[Find RESERVED · not projected · past grace]
    q1 --> r1[RELEASED · the gate refused before any provider call · audit]
    start --> q2[Find RESERVED · projected · past expires_at · never settled]
    q2 --> r2[HELD as UNKNOWN_OUTCOME · idempotency claim marked unknown · audit]
    start --> q3[Find UNKNOWN_OUTCOME past the policy window]
    q3 --> s1[SETTLE at the estimate · audit]
    start --> q4[Rebuild the Redis projection from budget_window_usage<br/>for every recently active tenant]
    start --> q5[Find IN_PROGRESS idempotency claims past the stale window]
    q5 --> r5[Mark UNKNOWN_OUTCOME · audit]
```

Every terminal decision writes an audit record. An `UNKNOWN_OUTCOME` is **never silently deleted** —
it is resolved by an explicit, recorded policy decision, because that row represents real money
whose fate nobody observed.

**Changed from the first draft, deliberately (Phase 4, ADR-15).**

- A reservation that was projected and then outlived its expiry is **held**, not released. It belongs
  to a call that passed the gate and never settled: the process most likely died mid-call, and the
  provider may have run it. Releasing the capacity would let the tenant spend it a second time. Only
  a reservation that was *never projected* is released, because the gate refuses before any provider
  call in that case and the call provably did not run.
- A claim stuck in progress is marked unknown, not released, for the same reason: releasing the key
  invites a blind retry of a call that may have been billed.
- "Settle at actual when provider reconciliation is available" is not built. No provider billing API is
  integrated, so only the conservative policy exists: settle at the estimate once the policy window
  passes. The tenant may be charged for a call that never ran, never the reverse.

---

## 10. Status reference

| Status | Reached from | Reservation outcome | Charged? |
|---|---|---|---|
| `OK` | Flow 1 | `SETTLED` at actual | Yes |
| `FALLBACK_OK` | Flow 4 | `SETTLED` at actual | Yes |
| `CACHE_HIT_EXACT` / `_SEMANTIC` | Flow 2 | none taken | No |
| `IDEMPOTENT_REPLAY` | Flow 5 | none taken | No |
| `BUDGET_BLOCKED` | Flow 2 | none taken | No |
| `RISK_BLOCKED` | Flow 1 (screening) | none taken | No |
| `SENSITIVITY_BLOCKED` | Flow 1 (routing), and Flow 4 when every cleared model failed before a send | none taken, or `RELEASED` | No |
| `NOT_SENT` | Flow 4 | `RELEASED` | No |
| `RETRYABLE_FAILURE` (exhausted) | Flow 4 | `RELEASED` | No |
| `PROVIDER_CONTRACT_FAILURE` | Flow 4 | `SETTLED` at actual | Yes |
| `UNKNOWN_OUTCOME` | Flow 4, and Flow 7 when a stream is cut before its first chunk | held, then reconciled | Unknown → resolved by policy |
| `PARTIAL_STREAM` | Flow 7 | `SETTLED` at reported or estimated (`ESTIMATED` label stays) | Yes |
| `CACHE_DEGRADED` | annotation on another status | per that status | per that status |
| `GOVERNANCE_UNAVAILABLE` | Flow 3 | `RELEASED` by reconciler | No |

`NOT_SENT` is written on four built paths: a connection that never opened (retried, then released); a
model whose bulkhead is full or whose circuit is open with no fallback able to serve (reservation
released); a tenant at its concurrency cap (refused before any reservation is taken); and, after
failover, the last candidate failing the same way. `BUDGET_BLOCKED` has two refusal points: eligibility
before the cache, and admission under the row lock after a miss, when the estimate does not fit what
is left.

`RISK_BLOCKED` is written after the key is claimed and before any model is chosen: no budget step, no cache
lookup and no reservation run, the row has no model, and the key is released so a resubmission is screened again
instead of replaying as a success. The response is 422 `RISK_BLOCKED` and does not echo the request.

`SENSITIVITY_BLOCKED` (13.2, ADR-20) has two refusal points. At routing: the request was classified from what the
detectors found, no model in the catalogue is cleared for that level, so no reservation is taken and no cache lookup
runs; the row has no model. After a failed send: a cleared model could not send (breaker open, bulkhead full, no
connection) and a model that would have served was left out only because it is not cleared, so the reservation is
released and the request is refused rather than failed over to it. A failure after a send keeps its own status. The row
records the level, never what was detected. The key is released and the response is 422 `SENSITIVITY_BLOCKED`, with no
echo of the request. Free-form confidential text has no structure for a detector to find, so it is classed `PUBLIC`
unless the tenant's minimum is higher.

**Refusals that are not invocations.** `RATE_LIMITED` (429), `REQUEST_TOO_LARGE` (413), a bad token (401), a
wrong role (403) and a validation error (400) happen before a key is claimed. They write no ledger row, by
design: a flood of them must not become a flood of rows. Plan 5.7 and 5.6 name them; `RateLimitIT` and
`RequestSizeLimitIT` assert that nothing is written.

**Agent tool steps (D1.3.1, ADR-24).** Three more refusals happen before the claim and write no row, for the same
reason: `400 INVALID_TOOLS` (the contract's tool rules, checked in the controller), `403 TOOL_NOT_ALLOWED` (a tool name
off the calling client's allow-list) and `429 AGENT_RUN_LIMIT` (the run's step or token limit; a retry of an
already-claimed key goes on to the claim, so it still replays). A step that finds no tool-capable model writes one
`PROVIDER_CONTRACT_FAILURE` row with no model and certainty `NOT_EXECUTED`, like "no eligible model", releases the key
and answers `422 TOOLS_NOT_SUPPORTED`. A model that asks for a tool that was not offered is a
`PROVIDER_CONTRACT_FAILURE` with certainty `EXECUTED` (charged, `502`), and the call is not returned. No new status: an
agent step ends in the statuses above, and its row adds the run id, the tool names and counts and the finish reason.

This table is the specification `LedgerCompletenessTest` asserts against. If a new status is added
anywhere in the codebase without a row here and a test case, the build fails.

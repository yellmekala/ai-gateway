# Schema Design

Tables, indexes, constraints, and the reasoning behind each. Migrations live in `gateway-adapters`
and are versioned per phase. Companion docs: [TDD.md](TDD.md), [FLOWS.md](FLOWS.md),
[SYSTEM_DESIGN.md](SYSTEM_DESIGN.md).

**Three rules govern every table here:**

1. **Tenant first.** `tenant_id` is `NOT NULL` on every business table and leads every index that
   serves a read path. Cross-tenant reads must be impossible by construction, not by convention.
2. **No payload by default.** The ledger stores checksums and bounded metadata. The cache tables are
   the single documented exception (BRD §7) and carry their own controls.
3. **Money is `NUMERIC(18,8)`.** Never `float`, never `double precision`, never application-side
   rounding of a stored value.

---

## 1. Migration map

| Version | Phase | Contents |
|---|---|---|
| `V1` | 1 | `invocation_ledger` (partitioned), `idempotency_record` |
| `V2` | 2 | `prompt_template` (+ immutability trigger), `outbox_event`, `audit_event` |
| `V3` | 3 | `model_descriptor`, `price_entry` (+ immutability trigger), seed catalogue |
| `V4` | 4 | `budget_limit`, `budget_window_usage`, `budget_reservation`, `semantic_cache_entry` |
| `V5` | 5 | `security_audit` |
| `V6` | 6 | `eval_case`, `eval_run` |
| `V7` | 8 | outbox publish markers, DLQ tracking |
| `V10` | 13.1 | `invocation_ledger.first_token_ms` (nullable, checked non-negative); V8 and V9 are listed in the migration folder |
| `V11` | 13.2 | `model_descriptor.max_sensitivity` (NOT NULL, default `INTERNAL`, checked), `invocation_ledger.data_sensitivity` (nullable, checked), seed model `stub-private` (`RESTRICTED`, not fallback-eligible) with a zero price row |
| `V12` | 14.1 | `eval_judge_score` (insert-only through the V6 trigger function; FK to `eval_run`; one per run; nullable score, null exactly when nothing was scored; integer scores and reason codes in JSONB, never text). Promotion never reads it (ADR-22) |
| `V13` | D1.2.4 | `review_item` (human review queue; ids, reasons, score, level, detector counts; no text) |
| `V14` | D1.3.1 | `invocation_ledger.agent_run_id`, `tools_offered`, `tools_offered_count`, `tools_called`, `tool_calls_count`, `finish_reason` (all nullable; names CHECK-constrained to `[A-Za-z0-9_-]{1,64}` comma-joined, the run id to the `X-Agent-Run-Id` pattern; never arguments or results); partial index on `(tenant_id, agent_run_id, created_at)`; table `agent_run_usage (tenant_id, agent_run_id, steps, tokens)` for the per-run limits; `TOOL_CALLING` added to the seeded models' capabilities (ADR-24) |

Migrations are never edited after CI has applied them. A correction ships as a new version.

---

## 2. Ledger

The evidence table. Append-only, one row per terminal status, no payload.

```sql
CREATE TABLE invocation_ledger (
    id                    UUID          NOT NULL,
    tenant_id             VARCHAR(64)   NOT NULL,
    subject               VARCHAR(128)  NOT NULL,
    correlation_id        UUID          NOT NULL,
    idempotency_key       VARCHAR(128),
    task_class            VARCHAR(32)   NOT NULL,
    status                VARCHAR(32)   NOT NULL,
    model_key             VARCHAR(128),
    provider              VARCHAR(32),
    routing_reason        VARCHAR(256),
    is_fallback           BOOLEAN       NOT NULL DEFAULT FALSE,
    prompt_id             VARCHAR(128),
    prompt_version        INTEGER,
    resolved_prompt_hash  CHAR(64),                       -- SHA-256, never the text
    policy_version        VARCHAR(32)   NOT NULL,
    input_tokens          INTEGER,
    output_tokens         INTEGER,
    cached_input_tokens   INTEGER,
    usage_source          VARCHAR(24)   NOT NULL,         -- PROVIDER_REPORTED | ESTIMATED
    estimated_cost_usd    NUMERIC(18,8),
    actual_cost_usd       NUMERIC(18,8),
    pricing_version       VARCHAR(32),
    region                VARCHAR(32),
    gateway_latency_ms    INTEGER       NOT NULL,
    provider_latency_ms   INTEGER,
    first_token_ms        INTEGER,   -- V10 (13.1): streams only; provider send to first content chunk; NULL when none arrived
    data_sensitivity      VARCHAR(16), -- V11 (13.2): PUBLIC | INTERNAL | RESTRICTED; the level only, never what was detected; NULL on rows written before classification (replay, rate limit, risk block)
    cache_tier            VARCHAR(16),                    -- NONE | L1 | L2 | SEMANTIC
    execution_certainty   VARCHAR(16)   NOT NULL,         -- EXECUTED | NOT_EXECUTED | UNKNOWN
    reservation_id        UUID,
    retention_class       VARCHAR(24)   NOT NULL,
    created_at            TIMESTAMPTZ   NOT NULL,
    PRIMARY KEY (id, created_at)
) PARTITION BY RANGE (created_at);

CREATE INDEX idx_ledger_tenant_time   ON invocation_ledger (tenant_id, created_at DESC);
CREATE INDEX idx_ledger_status        ON invocation_ledger (tenant_id, status, created_at DESC);
CREATE INDEX idx_ledger_correlation   ON invocation_ledger (correlation_id);
CREATE INDEX idx_ledger_prompt        ON invocation_ledger (tenant_id, prompt_id, prompt_version);
CREATE INDEX idx_ledger_unknown       ON invocation_ledger (tenant_id, created_at)
                                      WHERE status = 'UNKNOWN_OUTCOME';
```

**Why the primary key includes `created_at`.** Postgres requires the partition key in the primary
key of a partitioned table. `id` alone is unique in practice; the composite is a partitioning
consequence, not a modelling choice, and it is worth being able to say so.

**Why a partial index on `UNKNOWN_OUTCOME`.** It is the row set the reconciler and the operator both
query most often, and it is a tiny fraction of the table. A partial index keeps that query fast
without paying for it on every insert.

**Append-only enforcement.** No repository method issues `UPDATE` or `DELETE`. Belt and braces:

```sql
CREATE RULE ledger_no_update AS ON UPDATE TO invocation_ledger DO INSTEAD NOTHING;
CREATE RULE ledger_no_delete AS ON DELETE TO invocation_ledger DO INSTEAD NOTHING;
```

Retention operates by dropping whole partitions, which the rules do not block.

### 2.1 Partition maintenance — a real operational job

Monthly partitions alone solve nothing without the jobs around them:

| Job | Cadence | Behaviour |
|---|---|---|
| Create future partitions | Daily | Maintains at least three months ahead. Alerts if the horizon shrinks — a missing partition is an insert failure, i.e. an outage |
| Archive | Monthly | Partitions older than the hot window exported to object storage in a documented format |
| Detach and drop | Monthly | Only after archive confirmation; per `retention_class` |
| Restore rehearsal | Quarterly | **Tested restore, not assumed.** An untested backup is a hope |

Operator queries are **bounded at query time**: the API rejects unbounded ledger scans and requires
a time range, defaulting to the hot window.

---

## 3. Idempotency

```sql
CREATE TABLE idempotency_record (
    id                   UUID          PRIMARY KEY,
    tenant_id            VARCHAR(64)   NOT NULL,
    idempotency_key      VARCHAR(128)  NOT NULL,
    request_fingerprint  CHAR(64)      NOT NULL,     -- SHA-256 of canonical request
    state                VARCHAR(24)   NOT NULL,     -- IN_PROGRESS | COMPLETED | UNKNOWN_OUTCOME
    ledger_id            UUID,
    response_ref         TEXT,
    claimed_at           TIMESTAMPTZ   NOT NULL,
    completed_at         TIMESTAMPTZ,
    expires_at           TIMESTAMPTZ   NOT NULL,
    CONSTRAINT uq_idem UNIQUE (tenant_id, idempotency_key)
);
CREATE INDEX idx_idem_expiry ON idempotency_record (expires_at) WHERE state = 'IN_PROGRESS';
```

The unique constraint is the concurrency control. A second request with the same key hits a
constraint violation on insert, which the service translates:

| Existing state | Fingerprint | Response |
|---|---|---|
| `IN_PROGRESS` | matches | `409 IDEMPOTENCY_IN_PROGRESS` (no `202`, no polling) |
| `COMPLETED` | matches | Replay the stored outcome, status `IDEMPOTENT_REPLAY` |
| `UNKNOWN_OUTCOME` | matches | `409 IDEMPOTENCY_UNKNOWN_OUTCOME` — the caller decides |
| any | **differs** | `422` — key reuse with a different body is a client bug, never silently accepted |

Stale `IN_PROGRESS` rows past `expires_at` are reclaimed by the reconciler, which also resolves the
reservation they were holding.

---

## 4. Budget

Three tables. `budget_limit` is configuration, `budget_window_usage` is the authoritative balance,
`budget_reservation` is the in-flight ledger.

```sql
CREATE TABLE budget_limit (
    id               UUID          PRIMARY KEY,
    tenant_id        VARCHAR(64)   NOT NULL,
    token_limit      BIGINT,
    cost_ceiling_usd NUMERIC(18,8),
    window_seconds   INTEGER       NOT NULL,
    enforcement      VARCHAR(16)   NOT NULL,      -- HARD_STOP | ALERT_ONLY
    updated_by       VARCHAR(128)  NOT NULL,
    updated_at       TIMESTAMPTZ   NOT NULL,
    CONSTRAINT uq_budget_tenant UNIQUE (tenant_id)
);

CREATE TABLE budget_window_usage (
    id                        UUID          PRIMARY KEY,
    tenant_id                 VARCHAR(64)   NOT NULL,
    window_start              TIMESTAMPTZ   NOT NULL,
    settled_tokens            BIGINT        NOT NULL DEFAULT 0,
    settled_cost_usd          NUMERIC(18,8) NOT NULL DEFAULT 0,
    active_reserved_tokens    BIGINT        NOT NULL DEFAULT 0,
    active_reserved_cost_usd  NUMERIC(18,8) NOT NULL DEFAULT 0,
    version                   BIGINT        NOT NULL DEFAULT 0,
    updated_at                TIMESTAMPTZ   NOT NULL,
    CONSTRAINT uq_window UNIQUE (tenant_id, window_start),
    CONSTRAINT ck_non_negative CHECK (
        settled_tokens >= 0 AND active_reserved_tokens >= 0
        AND settled_cost_usd >= 0 AND active_reserved_cost_usd >= 0)
);

CREATE TABLE budget_reservation (
    id                   UUID          PRIMARY KEY,
    tenant_id            VARCHAR(64)   NOT NULL,
    window_start         TIMESTAMPTZ   NOT NULL,
    idempotency_key      VARCHAR(128),
    model_key            VARCHAR(128)  NOT NULL,
    estimated_tokens     BIGINT        NOT NULL,
    estimated_cost_usd   NUMERIC(18,8) NOT NULL,
    actual_tokens        BIGINT,
    actual_cost_usd      NUMERIC(18,8),
    state                VARCHAR(24)   NOT NULL,   -- RESERVED | SETTLED | RELEASED
                                                   -- | UNKNOWN_OUTCOME | EXPIRED
    projected_to_cache   BOOLEAN       NOT NULL DEFAULT FALSE,
    ledger_id            UUID,
    reserved_at          TIMESTAMPTZ   NOT NULL,
    settled_at           TIMESTAMPTZ,
    expires_at           TIMESTAMPTZ   NOT NULL
);
CREATE INDEX idx_res_open    ON budget_reservation (tenant_id, window_start)
                             WHERE state IN ('RESERVED','UNKNOWN_OUTCOME');
CREATE INDEX idx_res_expiry  ON budget_reservation (expires_at)
                             WHERE state IN ('RESERVED','UNKNOWN_OUTCOME');
CREATE INDEX idx_res_unprojected ON budget_reservation (reserved_at)
                             WHERE state = 'RESERVED' AND projected_to_cache = FALSE;
```

### 4.1 Availability arithmetic

```
available_tokens = token_limit − settled_tokens − active_reserved_tokens
available_cost   = cost_ceiling − settled_cost   − active_reserved_cost
```

A reservation **protects concurrent capacity; it is not billed usage.** That distinction is why
`settled_*` and `active_reserved_*` are separate columns rather than one running total — conflating
them makes it impossible to answer "what did this tenant actually spend?" after the fact.

### 4.2 The reservation sequence

```sql
BEGIN;
SELECT * FROM budget_window_usage
 WHERE tenant_id = ? AND window_start = ? FOR UPDATE;      -- authoritative serialization
-- compute availability; abort with BUDGET_BLOCKED if insufficient
INSERT INTO budget_reservation (...) VALUES (..., 'RESERVED', FALSE, ...);
UPDATE budget_window_usage
   SET active_reserved_tokens = active_reserved_tokens + ?,
       active_reserved_cost_usd = active_reserved_cost_usd + ?,
       version = version + 1
 WHERE id = ?;
COMMIT;                                                   -- reservation now durable
-- then: project to Redis; on success set projected_to_cache = TRUE
-- on projection failure: GOVERNANCE_UNAVAILABLE, no provider call, reconciler releases
```

`projected_to_cache` is what makes the dual write **recoverable** rather than atomic (ADR-16). The
`idx_res_unprojected` partial index is the reconciler's work queue.

**Settlement** moves the estimate out of `active_reserved_*` and the actual into `settled_*` in one
transaction, sets `state = 'SETTLED'`, and records the variance implicitly by retaining both the
estimate and the actual on the row.

### 4.3 Reconciler duties

| Condition | Action |
|---|---|
| `RESERVED`, `projected_to_cache = FALSE`, older than the grace period | Release. The gate refuses before any provider call when the projection fails, so the call never ran. Audited |
| `RESERVED`, `projected_to_cache = TRUE`, past `expires_at`, never settled | **Hold as `UNKNOWN_OUTCOME`**, mark the idempotency claim unknown, audit. Not released: the process stopped between the gate and settlement, and the provider may have run the call. The first draft released these (ADR-15) |
| `UNKNOWN_OUTCOME` past the policy window | Settle at the estimate, audited. **Never silently deleted** |
| Redis projection drift | Rebuild the snapshot from `budget_window_usage` for every tenant with window activity in the last day |

### 4.4 Changes from the first draft (V4)

- **Constraints added:** `ck_budget_bound` (a limit needs a token limit, a cost ceiling, or both),
  `ck_budget_enforcement`, `ck_budget_window` (60 seconds to 31 days) and `ck_res_state`.
- **Indexes:** `idx_res_expiry` is partial on `state = 'RESERVED' AND projected_to_cache = TRUE`, the
  reconciler's stranded-call query. `idx_res_unknown` serves the policy-window query. `idx_window_updated`
  on `budget_window_usage(updated_at)` serves the "recently active tenants" scan.
- **The window row may not exist** for the first call in a window, so the reservation transaction does
  `INSERT ... ON CONFLICT DO NOTHING`, then `SELECT ... FOR UPDATE`, in one transaction.
- **Lock order** is always the reservation row, then the window row. `reserve` only inserts a new
  reservation, so it never waits on one: no cycle, no deadlock.
- **Windows are fixed and epoch-aligned:** `floor(epoch / window_seconds) * window_seconds`, so every
  replica computes the same window with no coordination. Fixed, not sliding: a burst either side of a
  boundary can spend close to two windows' worth in a short span. Stated, not hidden.
- **A reservation holds the worst case:** estimated input plus the output ceiling, which is the
  model's maximum output unless the caller sets `maxOutputTokens`. In the Phase 3 live run the
  pre-call estimate was about 4.5 times the settled cost. A caller that sets a realistic
  `maxOutputTokens` reserves, and so blocks, proportionally less.

---

## 5. Prompt registry

```sql
CREATE TABLE prompt_template (
    id                  UUID          PRIMARY KEY,
    tenant_id           VARCHAR(64)   NOT NULL,
    prompt_id           VARCHAR(128)  NOT NULL,
    version             INTEGER       NOT NULL,
    checksum            CHAR(64)      NOT NULL,     -- over system + template + settings
    system_prompt       TEXT          NOT NULL,
    user_template       TEXT          NOT NULL,
    variable_schema     JSONB         NOT NULL,     -- declared variables; unknown ones rejected
    generation_settings JSONB         NOT NULL,
    status              VARCHAR(16)   NOT NULL,     -- DRAFT|CANDIDATE|ACTIVE|ROLLED_BACK
    created_by          VARCHAR(128)  NOT NULL,
    created_at          TIMESTAMPTZ   NOT NULL,
    activated_at        TIMESTAMPTZ,
    activation_eval_run UUID,
    CONSTRAINT uq_prompt_version UNIQUE (tenant_id, prompt_id, version)
);

-- exactly one ACTIVE per tenant per prompt, enforced by the database
CREATE UNIQUE INDEX uq_prompt_active
    ON prompt_template (tenant_id, prompt_id)
    WHERE status = 'ACTIVE';
```

**Immutability** is enforced by a `BEFORE UPDATE OR DELETE` trigger that **raises**: no change to
`system_prompt`, `user_template`, `variable_schema`, `generation_settings`, `checksum` or the
identity columns, and no delete. Only `status`, `activated_at` and `activation_eval_run` may change,
and only inside the promotion transaction. It raises rather than silently ignoring (as the ledger's
rules do) because a caller who edits a prompt believes they changed something an evaluation was tied
to, and should hear otherwise. The checksum also covers the variable schema: widening a length cap
changes what the prompt can be made to say.

The link from a promotion to its evaluation is the `activation_eval_run` column, populated from
Phase 6. A separate `prompt_eval_link` table, listed for V2 in earlier drafts, was dropped as
redundant with that column.

```sql
CREATE TABLE audit_event (
    id          UUID          PRIMARY KEY,
    tenant_id   VARCHAR(64)   NOT NULL,
    actor       VARCHAR(128)  NOT NULL,
    action      VARCHAR(48)   NOT NULL,   -- PROMPT_REGISTERED | PROMPT_PROMOTED | PROMPT_ROLLED_BACK | PROMPT_PROMOTION_REFUSED
    target_type VARCHAR(32)   NOT NULL,
    target_id   VARCHAR(160)  NOT NULL,   -- e.g. recon.summary@3
    details     JSONB         NOT NULL,   -- ids, versions, checksums, reason codes; never prompt text
    created_at  TIMESTAMPTZ   NOT NULL
);
-- append-only, same rules as the ledger
```

A refused promotion is written in its own transaction after the attempt rolls back, so the refusal
survives as an audit fact.

The partial unique index is the important line. Application code cannot create two active versions
even under concurrent promotion, because the database refuses.

---

## 6. Evaluation

```sql
CREATE TABLE eval_case (
    id             UUID          PRIMARY KEY,
    tenant_id      VARCHAR(64)   NOT NULL,
    prompt_id      VARCHAR(128)  NOT NULL,
    dataset_version INTEGER      NOT NULL,
    input_payload  JSONB         NOT NULL,
    assertion_type VARCHAR(32)   NOT NULL,
    assertion_spec JSONB         NOT NULL,
    weight         NUMERIC(5,2)  NOT NULL DEFAULT 1.0,
    CONSTRAINT uq_case UNIQUE (tenant_id, prompt_id, dataset_version, id)
);

CREATE TABLE eval_run (
    id                 UUID          PRIMARY KEY,
    tenant_id          VARCHAR(64)   NOT NULL,
    prompt_id          VARCHAR(128)  NOT NULL,
    candidate_version  INTEGER       NOT NULL,
    candidate_checksum CHAR(64)      NOT NULL,     -- binds the run to exact content
    dataset_version    INTEGER       NOT NULL,
    pinned_settings    JSONB         NOT NULL,
    passed             INTEGER       NOT NULL,
    failed             INTEGER       NOT NULL,
    score_pct          NUMERIC(5,2)  NOT NULL,
    threshold_pct      NUMERIC(5,2)  NOT NULL,
    promotion_allowed  BOOLEAN       NOT NULL,
    failing_cases      JSONB,
    ran_by             VARCHAR(128)  NOT NULL,
    ran_at             TIMESTAMPTZ   NOT NULL
);
```

`candidate_checksum` is the anti-drift control: promotion verifies that the checksum on the run
matches the version being promoted. Evaluating v3 and then promoting a silently edited v3 is
impossible, because v3 is immutable and the checksums would differ.

**Built as (V6, not V4: V4 and V5 were taken).** Differences from the sketch above:
- `eval_case` gained `case_key` (the stable name a failing-case list uses; unique per dataset version), `created_by`
  and `created_at`, and a CHECK on the assertion type and on the weight range. The unique key is
  `(tenant_id, prompt_id, dataset_version, case_key)`, because the row id is random.
- One assertion per case row, as sketched. A case that needs two checks is two rows, which is two calls.
- `eval_run.failing_cases` is `NOT NULL` with default `[]`, holding case keys, assertion types and reason codes only.
- `eval_run` carries CHECKs: counts positive, score and threshold in range, a well-formed lower-case-hex checksum,
  and `promotion_allowed = (score_pct >= threshold_pct)`, so a run cannot contradict itself.
- Both tables are insert-only: a trigger raises on `UPDATE` and `DELETE`. A correction is a new dataset version or a new run.
- The link from a promotion to its evidence is `prompt_template.activation_eval_run`, set by the promotion transaction.
  A rollback leaves it as it was: it names the run that cleared the version the first time.

### 6.1 Advisory judge scores (V12, Phase 14.1, ADR-22)

```sql
CREATE TABLE eval_judge_score (
    id UUID PRIMARY KEY, tenant_id VARCHAR(64) NOT NULL,
    eval_run_id UUID NOT NULL REFERENCES eval_run (id),
    rubric_id VARCHAR(64) NOT NULL, rubric_version INTEGER NOT NULL,
    judged INTEGER NOT NULL, not_scored INTEGER NOT NULL,
    advisory_score_pct NUMERIC(5,2),        -- NULL exactly when judged = 0: no score, not zero
    judge_cost_usd NUMERIC(18,8) NOT NULL,  -- sum of the judge calls' ledger rows
    cases JSONB NOT NULL,                   -- [{caseKey, scores:{criterion:int}} | {caseKey, reason}]
    ran_by VARCHAR(128) NOT NULL, ran_at TIMESTAMPTZ NOT NULL,
    UNIQUE (tenant_id, eval_run_id)
);
```

- A separate table on purpose: `eval_run` is promotion evidence and this is not. No promotion query touches it.
- Insert-only through the same `eval_immutable()` trigger as V6.
- No text: no judge reply, no answer, no input. Each judge call has its own `invocation_ledger` row (idempotency key
  `judge-<eval run id>-<case key>`), which is where cost and status live.

---

## 7. Catalogue and pricing

```sql
CREATE TABLE model_descriptor (
    model_key          VARCHAR(128)  PRIMARY KEY,
    provider           VARCHAR(32)   NOT NULL,     -- STUB | OPENAI | BEDROCK
    provider_model_id  VARCHAR(128)  NOT NULL,
    capabilities       TEXT[]        NOT NULL,     -- checked against the Capability enum
    context_window     INTEGER       NOT NULL,
    max_output         INTEGER       NOT NULL,
    region             VARCHAR(32)   NOT NULL,
    lifecycle          VARCHAR(24)   NOT NULL,     -- ACTIVE | DEPRECATED | RETIRED
    fallback_eligible  BOOLEAN       NOT NULL,
    token_encoding     VARCHAR(32)   NOT NULL,     -- the model's tokeniser, for pre-call estimates
    max_sensitivity    VARCHAR(16)   NOT NULL DEFAULT 'INTERNAL'  -- V11 (13.2): highest level the model may receive; a declaration, not a verification of hosting
);

CREATE TABLE price_entry (
    id                   UUID          PRIMARY KEY,
    model_key            VARCHAR(128)  NOT NULL REFERENCES model_descriptor(model_key),
    pricing_version      VARCHAR(32)   NOT NULL,
    region               VARCHAR(32)   NOT NULL,
    input_per_1k         NUMERIC(18,8) NOT NULL,
    output_per_1k        NUMERIC(18,8) NOT NULL,
    cached_input_per_1k  NUMERIC(18,8),            -- null: cached input priced as ordinary input
    effective_from       TIMESTAMPTZ   NOT NULL,
    CONSTRAINT uq_price UNIQUE (model_key, pricing_version, region)
);
-- trg_price_entry_guard: BEFORE UPDATE OR DELETE raises.
```

**Changes from the first draft.** The `supports_streaming`, `supports_tools` and `supports_schema`
booleans were dropped: `capabilities[]` already says the same thing, and two sources for one fact
eventually disagree. `token_encoding` was added, because a token is not a token and the estimate
must use the selected model's tokeniser.

**Built as (V7).** `UPDATE model_descriptor SET capabilities = ARRAY['CHAT','STREAMING']` for `openai-gpt-4o-mini`, in the same release
that taught the OpenAI adapter to stream. No new table and no ledger column: a stream's end is the existing `status`, `usage_source`,
`execution_certainty` and `routing_reason` (for example `stream client_disconnected after 7 chunk(s)`, bounded to 256 characters,
no text).

**Seed data.** Two zero-priced stub models for the development loop, and `openai-gpt-4o-mini` with
the provider's published list price at the time of writing, recorded as `pricing_version =
'openai-list-2024-07'`. That row is configuration copied from a public price page, not a
measurement; check the provider's current price before quoting any cost figure.

**Price in force.** The row with the latest `effective_from` at or before the call, for the model's
region. The ledger carries that row's `pricing_version` and `region` on every row where a model was
chosen, whatever the outcome.

Pricing is versioned and never updated in place, and the database enforces it with a trigger that
raises on `UPDATE` or `DELETE`. A ledger row from March priced at
`pricing_version = '2026-03'` stays explainable after an April price change — which is the whole
reason `pricing_version` is denormalised onto the ledger.

---

## 8. Security audit

```sql
CREATE TABLE security_audit (
    id             UUID          PRIMARY KEY,
    tenant_id      VARCHAR(64)   NOT NULL,
    subject        VARCHAR(128)  NOT NULL,
    correlation_id UUID          NOT NULL,
    detector_type  VARCHAR(32)   NOT NULL,
    match_count    INTEGER       NOT NULL,
    risk_score     NUMERIC(5,2),
    action         VARCHAR(16)   NOT NULL,      -- ALLOW | ANNOTATE | BLOCK | MASK
    created_at     TIMESTAMPTZ   NOT NULL
);
```

**No matched value, no surrounding context, no sample.** A detector table that stores what it
detected is a table full of exactly the data the detector exists to protect. Count and type are
sufficient for audit; anything more is a liability.

Separate from the ledger deliberately: different retention, different access role
(`SECURITY_AUDITOR`), different query patterns.

**Built as (V5).** One row per detector type that fired, plus one `INJECTION` row when any injection signal
matched. `match_count` must be positive, `risk_score` is between 0 and 1 and set only on `INJECTION` rows, and
`action` is checked against `ALLOW | ANNOTATE | BLOCK | MASK`. A trigger rejects `UPDATE`; retention may delete
whole rows by age. Rows are written in the same transaction as the invocation's ledger row and share its
`correlation_id`. There is still no read endpoint (Phase 9 built the console without one: a detector-count view was not needed for the golden path and would want its own role), so the `SECURITY_AUDITOR` role
is not used by any route.

---

## 9. Cache tables — the documented exception

```sql
CREATE TABLE semantic_cache_entry (
    id                  UUID          PRIMARY KEY,
    tenant_id           VARCHAR(64)   NOT NULL,
    task_class          VARCHAR(32)   NOT NULL,
    model_key           VARCHAR(128)  NOT NULL,
    prompt_checksum     CHAR(64)      NOT NULL,
    embedding_model     VARCHAR(64)   NOT NULL,
    similarity_threshold NUMERIC(4,3) NOT NULL,
    request_ciphertext  BYTEA         NOT NULL,   -- encrypted, minimised
    response_ciphertext BYTEA         NOT NULL,
    embedding           VECTOR(1536)  NOT NULL,
    hit_count           INTEGER       NOT NULL DEFAULT 0,
    created_at          TIMESTAMPTZ   NOT NULL,
    expires_at          TIMESTAMPTZ   NOT NULL
);

CREATE INDEX idx_semantic_hnsw ON semantic_cache_entry
    USING hnsw (embedding vector_cosine_ops) WITH (m = 16, ef_construction = 64);
CREATE INDEX idx_semantic_tenant ON semantic_cache_entry (tenant_id, task_class, expires_at);
```

**Tenant filtering happens inside the query**, never after fusion:

```sql
SELECT id, response_ciphertext, 1 - (embedding <=> :q) AS similarity
  FROM semantic_cache_entry
 WHERE tenant_id = :tenantId              -- inside, not a post-filter
   AND task_class = :taskClass
   AND model_key = :modelKey
   AND embedding_model = :embeddingModel
   AND expires_at > now()
 ORDER BY embedding <=> :q
 LIMIT 1;
```

A negative test asserts that a query in tenant A's context cannot return tenant B's entry even when
B's entry is the nearest neighbour by a wide margin. That test is release-blocking.

**Built as (V4).** The table is `UNLOGGED`: not written to the WAL, so not shipped to streaming replicas or
included in physical backups, and truncated after a crash. That is the "excluded from backups" control for
this tier; a logical `pg_dump` still includes its rows, so use `--no-unlogged-table-data`. The extension is
installed into `public` and referenced schema-qualified (`public.vector`, `OPERATOR(public.<=>)`), so the
table works whatever schema a migration runs in. The index is `hnsw (embedding vector_cosine_ops) WITH
(m = 16, ef_construction = 200)`, chosen from the Phase 4 sweep with `hnsw.ef_search = 40` set per lookup:
see `docs/HNSW_SWEEP.md`. Every lookup also sets `hnsw.iterative_scan = strict_order`, reads it back, and
refuses to run without it.

**Controls on both cache tiers** (BRD §7): short TTL, encryption at rest, excluded from backups by
default, per-tenant purge, never an audit source.

---

## 10. Outbox

```sql
CREATE TABLE outbox_event (
    id             UUID          PRIMARY KEY,
    tenant_id      VARCHAR(64)   NOT NULL,
    aggregate_type VARCHAR(64)   NOT NULL,
    aggregate_id   UUID          NOT NULL,
    topic          VARCHAR(128)  NOT NULL,
    event_type     VARCHAR(96)   NOT NULL,      -- envelope field; stored so the relay need not parse payload
    schema_version INTEGER       NOT NULL,
    correlation_id UUID,                        -- envelope field; null for registry events
    payload        JSONB         NOT NULL,      -- identifiers and numbers ONLY
    created_at     TIMESTAMPTZ   NOT NULL,
    published_at   TIMESTAMPTZ,                 -- durable publish marker
    publish_attempts INTEGER     NOT NULL DEFAULT 0,
    last_error     TEXT
);
CREATE INDEX idx_outbox_unpublished ON outbox_event (created_at)
    WHERE published_at IS NULL;
CREATE INDEX idx_outbox_poison ON outbox_event (publish_attempts)
    WHERE published_at IS NULL AND publish_attempts >= 5;
```

Relay claims rows with `FOR UPDATE SKIP LOCKED` so every replica can participate safely.

**Retention deletes only after `published_at` is set, plus a replay window** — typically seven days.
Deleting on publish alone removes the ability to replay a consumer that failed after acknowledgement.

**Poison events** (attempts ≥ threshold) stop being retried, raise an alert with named ownership,
and require explicit operator approval to replay or discard. They are never dropped silently.

---

## 11. Index strategy summary

Every index that serves a read path leads with `tenant_id`. This is not only a performance choice —
it means the query plan for a tenant-scoped read cannot accidentally become a full scan that touches
other tenants' rows. Partial indexes are used wherever the interesting row set is a small fraction of
the table: unknown outcomes, open reservations, unprojected reservations, unpublished outbox rows,
poison events, active prompts. Each keeps a hot operational query fast without taxing every insert.

---

## 12. Phase 8 additions

**Gateway schema, migration V8** (`V8__outbox_retention_index.sql`): an index on `outbox_event (published_at)` restricted to
published rows, so the retention delete (published and past the replay window) does not scan the table.

**Aggregator schema `usage_agg`** (its own Flyway location `classpath:db/aggregator`, its own history table; nothing in it is read
by the gateway and the aggregator reads none of the gateway's tables):

| Table | Purpose | Notes |
|---|---|---|
| `processed_event` | Idempotency | Primary key `event_id`. Inserted with `ON CONFLICT DO NOTHING` in the same transaction as the rollup upsert. Retention at least the source topic's (8 days against 7) |
| `usage_rollup` | Hourly UTC buckets | Primary key `(tenant_id, bucket_start, model_key, status)`. Additive upserts. `actual_cost_usd NUMERIC(24,8)`; `status` is the raw value |
| `dead_letter` | DLQ workflow state | Positions, reason code, state, who requested, who decided. **No payload.** Unique on the source position; a CHECK constraint refuses a decision by the requester |
| `dead_letter_audit` | Who did what | Append-only: rules make `UPDATE` and `DELETE` no-ops. Details hold reason code, ticket id and requester, never record content |

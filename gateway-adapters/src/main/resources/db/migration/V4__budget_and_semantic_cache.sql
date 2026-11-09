-- Phase 4: budget (authoritative in Postgres, ADR-11) and the semantic cache (ADR-5).

-- Configuration. A tenant with no row gets the configured default limit, never "unlimited".
CREATE TABLE budget_limit (
    id               UUID          PRIMARY KEY,
    tenant_id        VARCHAR(64)   NOT NULL,
    token_limit      BIGINT,
    cost_ceiling_usd NUMERIC(18,8),
    window_seconds   INTEGER       NOT NULL,
    enforcement      VARCHAR(16)   NOT NULL,
    updated_by       VARCHAR(128)  NOT NULL,
    updated_at       TIMESTAMPTZ   NOT NULL,
    CONSTRAINT uq_budget_tenant UNIQUE (tenant_id),
    CONSTRAINT ck_budget_bound CHECK (token_limit IS NOT NULL OR cost_ceiling_usd IS NOT NULL),
    CONSTRAINT ck_budget_enforcement CHECK (enforcement IN ('HARD_STOP', 'ALERT_ONLY')),
    CONSTRAINT ck_budget_window CHECK (window_seconds BETWEEN 60 AND 2678400)
);

-- The authoritative balance per tenant window. Settled usage and active reservations are separate
-- columns: a reservation protects concurrent capacity, it is not billed usage. version increases on
-- every change and orders projections to Redis.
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
CREATE INDEX idx_window_updated ON budget_window_usage (updated_at);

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
    state                VARCHAR(24)   NOT NULL,
    projected_to_cache   BOOLEAN       NOT NULL DEFAULT FALSE,
    ledger_id            UUID,
    reserved_at          TIMESTAMPTZ   NOT NULL,
    settled_at           TIMESTAMPTZ,
    expires_at           TIMESTAMPTZ   NOT NULL,
    CONSTRAINT ck_res_state CHECK (state IN ('RESERVED', 'SETTLED', 'RELEASED', 'UNKNOWN_OUTCOME', 'EXPIRED'))
);
CREATE INDEX idx_res_open    ON budget_reservation (tenant_id, window_start)
                             WHERE state IN ('RESERVED', 'UNKNOWN_OUTCOME');
CREATE INDEX idx_res_expiry  ON budget_reservation (expires_at)
                             WHERE state = 'RESERVED' AND projected_to_cache = TRUE;
CREATE INDEX idx_res_unprojected ON budget_reservation (reserved_at)
                             WHERE state = 'RESERVED' AND projected_to_cache = FALSE;
CREATE INDEX idx_res_unknown ON budget_reservation (reserved_at) WHERE state = 'UNKNOWN_OUTCOME';

-- Semantic cache: the documented exception to "no raw payload stored", with its controls.
-- UNLOGGED: not written to WAL, so not shipped to streaming replicas or included in physical
-- backups, and truncated after a crash. Losing a cache is acceptable; copying it everywhere is not.
-- Content is encrypted by the application (AES-256-GCM) before it reaches this table.
-- Installed once per database, into public, and referenced schema-qualified below, so the table
-- works whatever schema the migration runs in.
CREATE EXTENSION IF NOT EXISTS vector WITH SCHEMA public;

CREATE UNLOGGED TABLE semantic_cache_entry (
    id                   UUID          PRIMARY KEY,
    tenant_id            VARCHAR(64)   NOT NULL,
    task_class           VARCHAR(32)   NOT NULL,
    model_key            VARCHAR(128)  NOT NULL,
    prompt_checksum      CHAR(64)      NOT NULL,   -- digest of the context that must match exactly
    embedding_model      VARCHAR(64)   NOT NULL,
    similarity_threshold NUMERIC(4,3)  NOT NULL,
    request_ciphertext   BYTEA         NOT NULL,   -- encrypted, minimised: the final user message only
    response_ciphertext  BYTEA         NOT NULL,
    embedding            public.vector(1536) NOT NULL,
    hit_count            INTEGER       NOT NULL DEFAULT 0,
    created_at           TIMESTAMPTZ   NOT NULL,
    expires_at           TIMESTAMPTZ   NOT NULL
);

-- Parameters chosen from the 4.11 sweep (docs/HNSW_SWEEP.md): m = 16 and ef_construction = 200 with
-- ef_search = 40 gave 0.998 recall on hit-eligible queries at a p95 of about 4 ms on 10,000 vectors.
-- ef_construction mattered more than m at this size; m = 8 and m = 32 gave no better recall.
CREATE INDEX idx_semantic_hnsw ON semantic_cache_entry
    USING hnsw (embedding public.vector_cosine_ops) WITH (m = 16, ef_construction = 200);
CREATE INDEX idx_semantic_tenant ON semantic_cache_entry (tenant_id, task_class, expires_at);

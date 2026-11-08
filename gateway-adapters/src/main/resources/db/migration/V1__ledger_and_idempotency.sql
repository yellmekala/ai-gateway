-- Phase 1: invocation ledger (partitioned, append-only) and idempotency claims.
-- Never edit this file after CI has applied it. Corrections ship as a new version.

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
    resolved_prompt_hash  CHAR(64),
    policy_version        VARCHAR(32)   NOT NULL,
    input_tokens          INTEGER,
    output_tokens         INTEGER,
    cached_input_tokens   INTEGER,
    usage_source          VARCHAR(24)   NOT NULL,
    estimated_cost_usd    NUMERIC(18,8),
    actual_cost_usd       NUMERIC(18,8),
    pricing_version       VARCHAR(32),
    region                VARCHAR(32),
    gateway_latency_ms    INTEGER       NOT NULL,
    provider_latency_ms   INTEGER,
    cache_tier            VARCHAR(16),
    execution_certainty   VARCHAR(16)   NOT NULL,
    reservation_id        UUID,
    retention_class       VARCHAR(24)   NOT NULL,
    created_at            TIMESTAMPTZ   NOT NULL,
    -- Postgres requires the partition key in the primary key of a partitioned table.
    PRIMARY KEY (id, created_at)
) PARTITION BY RANGE (created_at);

CREATE INDEX idx_ledger_tenant_time ON invocation_ledger (tenant_id, created_at DESC);
CREATE INDEX idx_ledger_status      ON invocation_ledger (tenant_id, status, created_at DESC);
CREATE INDEX idx_ledger_correlation ON invocation_ledger (correlation_id);
CREATE INDEX idx_ledger_prompt      ON invocation_ledger (tenant_id, prompt_id, prompt_version);
CREATE INDEX idx_ledger_unknown     ON invocation_ledger (tenant_id, created_at)
    WHERE status = 'UNKNOWN_OUTCOME';

-- Append-only, belt and braces: no repository issues UPDATE or DELETE, and these rules make an
-- accidental one a silent no-op rather than a rewrite of evidence. Retention drops partitions,
-- which the rules do not block.
CREATE RULE ledger_no_update AS ON UPDATE TO invocation_ledger DO INSTEAD NOTHING;
CREATE RULE ledger_no_delete AS ON DELETE TO invocation_ledger DO INSTEAD NOTHING;

-- Bootstrap partitions: the current month and three ahead. After this the maintenance job keeps
-- the horizon; a missing partition is an insert failure, which is an outage.
DO $$
DECLARE
    month_start DATE := date_trunc('month', now() AT TIME ZONE 'UTC')::date;
    i INTEGER;
    from_date DATE;
    to_date DATE;
BEGIN
    FOR i IN 0..3 LOOP
        from_date := (month_start + make_interval(months => i))::date;
        to_date   := (month_start + make_interval(months => i + 1))::date;
        EXECUTE format(
            'CREATE TABLE IF NOT EXISTS %I PARTITION OF invocation_ledger FOR VALUES FROM (%L) TO (%L)',
            'invocation_ledger_' || to_char(from_date, 'YYYY_MM'), from_date, to_date);
    END LOOP;
END $$;

CREATE TABLE idempotency_record (
    id                   UUID          PRIMARY KEY,
    tenant_id            VARCHAR(64)   NOT NULL,
    idempotency_key      VARCHAR(128)  NOT NULL,
    request_fingerprint  CHAR(64)      NOT NULL,
    state                VARCHAR(24)   NOT NULL,
    ledger_id            UUID,
    response_ref         TEXT,
    claimed_at           TIMESTAMPTZ   NOT NULL,
    completed_at         TIMESTAMPTZ,
    expires_at           TIMESTAMPTZ   NOT NULL,
    -- The unique constraint IS the concurrency control. Not a lock, not a check-then-insert.
    CONSTRAINT uq_idem UNIQUE (tenant_id, idempotency_key),
    CONSTRAINT ck_idem_state CHECK (state IN ('IN_PROGRESS', 'COMPLETED', 'UNKNOWN_OUTCOME'))
);

CREATE INDEX idx_idem_expiry ON idempotency_record (expires_at) WHERE state = 'IN_PROGRESS';

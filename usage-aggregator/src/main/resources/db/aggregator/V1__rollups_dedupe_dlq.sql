-- usage-aggregator schema (Phase 8). Its own schema, its own Flyway history: the aggregator never reads the
-- gateway's tables, and the gateway never reads these. In a real deployment this is its own database and user.
-- Rollups are eventually correct, never authoritative: the ledger answers any question where correctness matters.
-- Never edit this file after CI has applied it. Corrections ship as a new version.

-- Idempotency by event id (EVENTS.md section 8). The primary key is the concurrency control: two deliveries of
-- one event race to insert, one wins, the other sees zero rows and does nothing.
CREATE TABLE processed_event (
    event_id     UUID         PRIMARY KEY,
    tenant_id    VARCHAR(64)  NOT NULL,
    processed_at TIMESTAMPTZ  NOT NULL
);
CREATE INDEX idx_processed_event_age ON processed_event (processed_at);

-- One row per tenant, hour, model and status: the same shape as the gateway's SQL rollup over the ledger, so the
-- two can be compared row for row. Upserts add, and addition is commutative, so arrival order does not matter and
-- a late event reopens its bucket instead of being dropped.
CREATE TABLE usage_rollup (
    tenant_id       VARCHAR(64)    NOT NULL,
    bucket_start    TIMESTAMPTZ    NOT NULL,
    model_key       VARCHAR(128)   NOT NULL,           -- '' for a call that never reached a model
    status          VARCHAR(64)    NOT NULL,           -- the raw value: an unknown status is recorded, not classified
    calls           BIGINT         NOT NULL,
    input_tokens    BIGINT         NOT NULL,
    output_tokens   BIGINT         NOT NULL,
    actual_cost_usd NUMERIC(24,8)  NOT NULL,
    estimated_calls BIGINT         NOT NULL,
    PRIMARY KEY (tenant_id, bucket_start, model_key, status)
);

-- Dead letters (EVENTS.md section 9). The record itself lives on the DLQ topic; this is the workflow around it:
-- who asked for what, who approved it. No payload is stored here, only where to find the record and why it is here.
CREATE TABLE dead_letter (
    id               UUID          PRIMARY KEY,
    tenant_id        VARCHAR(64),                       -- from the record key; may be absent on a malformed record
    event_id         UUID,                              -- from the envelope when it could be read
    source_topic     VARCHAR(128)  NOT NULL,
    source_partition INTEGER       NOT NULL,
    source_offset    BIGINT        NOT NULL,
    dlq_topic        VARCHAR(128)  NOT NULL,
    dlq_partition    INTEGER       NOT NULL,
    dlq_offset       BIGINT        NOT NULL,
    reason_code      VARCHAR(96)   NOT NULL,            -- a code, never a value
    attempts         INTEGER       NOT NULL,
    first_failure_at TIMESTAMPTZ   NOT NULL,
    entered_at       TIMESTAMPTZ   NOT NULL,
    status           VARCHAR(24)   NOT NULL,
    requested_action VARCHAR(8),
    requested_by     VARCHAR(128),
    requested_at     TIMESTAMPTZ,
    request_reason   VARCHAR(32),
    ticket           VARCHAR(32),
    decided_by       VARCHAR(128),
    decided_at       TIMESTAMPTZ,
    CONSTRAINT uq_dead_letter_source UNIQUE (source_topic, source_partition, source_offset),
    CONSTRAINT ck_dead_letter_status CHECK (status IN
        ('PENDING', 'REPLAY_REQUESTED', 'DISCARD_REQUESTED', 'REPLAYED', 'DISCARDED')),
    CONSTRAINT ck_dead_letter_action CHECK (requested_action IS NULL OR requested_action IN ('REPLAY', 'DISCARD')),
    -- Two people: whoever asked is not whoever approved. The service checks it first; the database has the last word.
    CONSTRAINT ck_dead_letter_two_person CHECK (decided_by IS NULL OR requested_by IS NULL OR decided_by <> requested_by),
    CONSTRAINT ck_dead_letter_final_has_both CHECK (
        status NOT IN ('REPLAYED', 'DISCARDED') OR (requested_by IS NOT NULL AND decided_by IS NOT NULL))
);
CREATE INDEX idx_dead_letter_status ON dead_letter (status, entered_at);

-- Append-only record of every transition, with who and when.
CREATE TABLE dead_letter_audit (
    id             UUID         PRIMARY KEY,
    dead_letter_id UUID         NOT NULL REFERENCES dead_letter (id),
    actor          VARCHAR(128) NOT NULL,
    action         VARCHAR(24)  NOT NULL,
    details        JSONB        NOT NULL,               -- codes and ids only
    at             TIMESTAMPTZ  NOT NULL
);
CREATE INDEX idx_dead_letter_audit_entry ON dead_letter_audit (dead_letter_id, at);
CREATE RULE dead_letter_audit_no_update AS ON UPDATE TO dead_letter_audit DO INSTEAD NOTHING;
CREATE RULE dead_letter_audit_no_delete AS ON DELETE TO dead_letter_audit DO INSTEAD NOTHING;

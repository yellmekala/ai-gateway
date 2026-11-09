-- Phase 6: evaluation datasets and runs. Promotion evidence.
-- Never edit this file after CI has applied it. Corrections ship as a new version.
--
-- Both tables are insert-only (triggers below). A dataset version is a fixture other runs were scored
-- against; a run is evidence a promotion was cleared by. Editing either afterwards would let history
-- say something it did not say at the time. Corrections are a new dataset version or a new run.
--
-- eval_case holds synthetic test inputs only. The application refuses a dataset in which a structured
-- identifier detector fires, but that check is pattern-based: the rule for authors is "synthetic".

CREATE TABLE eval_case (
    id              UUID          PRIMARY KEY,
    tenant_id       VARCHAR(64)   NOT NULL,
    prompt_id       VARCHAR(128)  NOT NULL,
    dataset_version INTEGER       NOT NULL,
    case_key        VARCHAR(64)   NOT NULL,   -- stable name used in failing-case lists
    input_payload   JSONB         NOT NULL,   -- prompt variables for this case
    assertion_type  VARCHAR(32)   NOT NULL,
    assertion_spec  JSONB         NOT NULL,
    weight          NUMERIC(5,2)  NOT NULL DEFAULT 1.00,
    created_by      VARCHAR(128)  NOT NULL,
    created_at      TIMESTAMPTZ   NOT NULL,
    CONSTRAINT uq_eval_case_key UNIQUE (tenant_id, prompt_id, dataset_version, case_key),
    CONSTRAINT ck_eval_case_version CHECK (dataset_version >= 1),
    CONSTRAINT ck_eval_case_weight CHECK (weight >= 0.01 AND weight <= 100),
    CONSTRAINT ck_eval_case_type CHECK (assertion_type IN
        ('EQUALS', 'CONTAINS', 'NOT_CONTAINS', 'ONE_OF', 'MATCHES_REGEX', 'MIN_LENGTH', 'MAX_LENGTH', 'MAX_LINES'))
);

CREATE INDEX idx_eval_case_dataset ON eval_case (tenant_id, prompt_id, dataset_version);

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
    failing_cases      JSONB         NOT NULL DEFAULT '[]'::jsonb,   -- case keys and reason codes, never output
    ran_by             VARCHAR(128)  NOT NULL,
    ran_at             TIMESTAMPTZ   NOT NULL,
    CONSTRAINT ck_eval_run_counts CHECK (passed >= 0 AND failed >= 0 AND passed + failed > 0),
    CONSTRAINT ck_eval_run_score CHECK (score_pct >= 0 AND score_pct <= 100),
    CONSTRAINT ck_eval_run_threshold CHECK (threshold_pct > 0 AND threshold_pct <= 100),
    -- A run cannot claim it permits promotion when its own score is below its own threshold.
    CONSTRAINT ck_eval_run_consistent CHECK (promotion_allowed = (score_pct >= threshold_pct)),
    CONSTRAINT ck_eval_run_checksum CHECK (candidate_checksum ~ '^[0-9a-f]{64}$')
);

CREATE INDEX idx_eval_run_candidate ON eval_run (tenant_id, prompt_id, candidate_version, ran_at DESC);

-- Insert-only. These raise rather than silently ignoring, so a caller who tries hears about it.
CREATE FUNCTION eval_immutable() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION '% rows are insert-only; add a new dataset version or a new run', TG_TABLE_NAME
        USING ERRCODE = 'integrity_constraint_violation';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_eval_case_immutable
    BEFORE UPDATE OR DELETE ON eval_case
    FOR EACH ROW EXECUTE FUNCTION eval_immutable();

CREATE TRIGGER trg_eval_run_immutable
    BEFORE UPDATE OR DELETE ON eval_run
    FOR EACH ROW EXECUTE FUNCTION eval_immutable();

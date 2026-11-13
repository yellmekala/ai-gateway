-- Phase 14.1 (ADR-22): model-graded scores, stored next to evaluation runs and apart from them.
-- Never edit this file after CI has applied it. Corrections ship as a new version.
--
-- Advisory only. Promotion reads eval_run and never this table. A row holds integer scores per criterion
-- and reason codes: never the judge's text, never the candidate's output. Each judge call has its own
-- invocation_ledger row (idempotency key 'judge-<eval run id>-<case key>'); judge_cost_usd is their sum.

CREATE TABLE eval_judge_score (
    id                  UUID           PRIMARY KEY,
    tenant_id           VARCHAR(64)    NOT NULL,
    eval_run_id         UUID           NOT NULL REFERENCES eval_run (id),
    rubric_id           VARCHAR(64)    NOT NULL,
    rubric_version      INTEGER        NOT NULL,
    judged              INTEGER        NOT NULL,
    not_scored          INTEGER        NOT NULL,
    advisory_score_pct  NUMERIC(5,2),             -- null when no case was scored: no score, not zero
    judge_cost_usd      NUMERIC(18,8)  NOT NULL,
    cases               JSONB          NOT NULL,  -- [{caseKey, scores:{criterion:int}} | {caseKey, reason}]
    ran_by              VARCHAR(128)   NOT NULL,
    ran_at              TIMESTAMPTZ    NOT NULL,
    CONSTRAINT uq_eval_judge_run UNIQUE (tenant_id, eval_run_id),
    CONSTRAINT ck_eval_judge_counts CHECK (judged >= 0 AND not_scored >= 0 AND judged + not_scored > 0),
    CONSTRAINT ck_eval_judge_score CHECK (advisory_score_pct IS NULL OR (advisory_score_pct >= 0 AND advisory_score_pct <= 100)),
    CONSTRAINT ck_eval_judge_null_iff_none CHECK ((advisory_score_pct IS NULL) = (judged = 0)),
    CONSTRAINT ck_eval_judge_cost CHECK (judge_cost_usd >= 0)
);

CREATE TRIGGER trg_eval_judge_immutable
    BEFORE UPDATE OR DELETE ON eval_judge_score
    FOR EACH ROW EXECUTE FUNCTION eval_immutable();

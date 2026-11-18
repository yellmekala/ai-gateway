-- D1.2.4: human review queue for high-risk and sensitive calls.
-- Written in the same transaction as the call's ledger row. Like the ledger and security_audit, it holds no prompt
-- or response text: ids, the prompt hash, reasons, score, level, detector types and counts. The reviewer's decision is
-- a closed label, never free text.

CREATE TABLE review_item (
    id               UUID          PRIMARY KEY,
    tenant_id        VARCHAR(64)   NOT NULL,
    caller_subject   VARCHAR(128)  NOT NULL,
    ledger_id        UUID          NOT NULL,
    correlation_id   UUID          NOT NULL,
    prompt_id        VARCHAR(128),
    prompt_version   INTEGER,
    prompt_hash      CHAR(64),
    reasons          VARCHAR(96)   NOT NULL,   -- comma-separated ReviewReason names
    risk_score       NUMERIC(5,2)  CHECK (risk_score IS NULL OR (risk_score >= 0 AND risk_score <= 1)),
    risk_action      VARCHAR(16),
    data_sensitivity VARCHAR(16),
    detector_counts  JSONB         NOT NULL,   -- {"DETECTOR_TYPE": count}
    status           VARCHAR(16)   NOT NULL DEFAULT 'PENDING'
                     CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED')),
    label            VARCHAR(32)
                     CHECK (label IS NULL OR label IN
                            ('BENIGN', 'FALSE_POSITIVE', 'PROMPT_INJECTION', 'SENSITIVE_DATA', 'POLICY_VIOLATION')),
    reviewer         VARCHAR(128),
    created_at       TIMESTAMPTZ   NOT NULL,
    decided_at       TIMESTAMPTZ,
    CONSTRAINT ck_review_decided CHECK (
        (status = 'PENDING' AND label IS NULL AND reviewer IS NULL AND decided_at IS NULL)
        OR (status <> 'PENDING' AND label IS NOT NULL AND reviewer IS NOT NULL AND decided_at IS NOT NULL)),
    CONSTRAINT ck_review_not_self CHECK (reviewer IS NULL OR reviewer <> caller_subject)
);

CREATE INDEX review_item_tenant_status_idx ON review_item (tenant_id, status, created_at DESC);
CREATE UNIQUE INDEX review_item_ledger_idx ON review_item (tenant_id, ledger_id);

-- Only the decision columns may change, once, from PENDING. Rows are never deleted by the application.
CREATE FUNCTION review_item_guard() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'review_item rows are not deleted by the application'
            USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    IF OLD.status <> 'PENDING' THEN
        RAISE EXCEPTION 'review_item % is already decided', OLD.id
            USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    IF NEW.id               IS DISTINCT FROM OLD.id
       OR NEW.tenant_id        IS DISTINCT FROM OLD.tenant_id
       OR NEW.caller_subject   IS DISTINCT FROM OLD.caller_subject
       OR NEW.ledger_id        IS DISTINCT FROM OLD.ledger_id
       OR NEW.correlation_id   IS DISTINCT FROM OLD.correlation_id
       OR NEW.prompt_id        IS DISTINCT FROM OLD.prompt_id
       OR NEW.prompt_version   IS DISTINCT FROM OLD.prompt_version
       OR NEW.prompt_hash      IS DISTINCT FROM OLD.prompt_hash
       OR NEW.reasons          IS DISTINCT FROM OLD.reasons
       OR NEW.risk_score       IS DISTINCT FROM OLD.risk_score
       OR NEW.risk_action      IS DISTINCT FROM OLD.risk_action
       OR NEW.data_sensitivity IS DISTINCT FROM OLD.data_sensitivity
       OR NEW.detector_counts  IS DISTINCT FROM OLD.detector_counts
       OR NEW.created_at       IS DISTINCT FROM OLD.created_at THEN
        RAISE EXCEPTION 'review_item content is immutable; only the decision may be recorded'
            USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_review_item_guard
    BEFORE UPDATE OR DELETE ON review_item
    FOR EACH ROW EXECUTE FUNCTION review_item_guard();

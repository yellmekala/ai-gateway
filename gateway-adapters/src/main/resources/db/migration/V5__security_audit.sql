-- Phase 5: detection events. Type, count, score, action. Never the matched value, the text around it, or a sample.
-- Separate from the ledger on purpose: different retention, different readers, different query patterns.

CREATE TABLE security_audit (
    id             UUID          PRIMARY KEY,
    tenant_id      VARCHAR(64)   NOT NULL,
    subject        VARCHAR(128)  NOT NULL,
    correlation_id UUID          NOT NULL,
    detector_type  VARCHAR(32)   NOT NULL,
    match_count    INTEGER       NOT NULL CHECK (match_count > 0),
    risk_score     NUMERIC(5,2)  CHECK (risk_score IS NULL OR (risk_score >= 0 AND risk_score <= 1)),
    action         VARCHAR(16)   NOT NULL CHECK (action IN ('ALLOW', 'ANNOTATE', 'BLOCK', 'MASK')),
    created_at     TIMESTAMPTZ   NOT NULL
);

CREATE INDEX security_audit_tenant_time_idx ON security_audit (tenant_id, created_at);
CREATE INDEX security_audit_correlation_idx ON security_audit (correlation_id);

-- Append-only for content: an audit row is never rewritten. Retention may delete whole rows by age.
CREATE FUNCTION security_audit_no_update() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'security_audit rows are append-only';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER security_audit_no_update
    BEFORE UPDATE ON security_audit
    FOR EACH ROW EXECUTE FUNCTION security_audit_no_update();

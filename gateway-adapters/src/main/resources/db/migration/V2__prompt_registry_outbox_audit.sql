-- Phase 2: prompt registry, transactional outbox, audit trail.
-- Never edit this file after CI has applied it. Corrections ship as a new version.

CREATE TABLE prompt_template (
    id                  UUID          PRIMARY KEY,
    tenant_id           VARCHAR(64)   NOT NULL,
    prompt_id           VARCHAR(128)  NOT NULL,
    version             INTEGER       NOT NULL,
    checksum            CHAR(64)      NOT NULL,   -- system + template + variable schema + settings
    system_prompt       TEXT          NOT NULL,
    user_template       TEXT          NOT NULL,
    variable_schema     JSONB         NOT NULL,
    generation_settings JSONB         NOT NULL,
    status              VARCHAR(16)   NOT NULL,
    created_by          VARCHAR(128)  NOT NULL,
    created_at          TIMESTAMPTZ   NOT NULL,
    activated_at        TIMESTAMPTZ,
    activation_eval_run UUID,                     -- set from Phase 6, when promotion needs an eval run
    CONSTRAINT uq_prompt_version UNIQUE (tenant_id, prompt_id, version),
    CONSTRAINT ck_prompt_status CHECK (status IN ('DRAFT', 'CANDIDATE', 'ACTIVE', 'ROLLED_BACK')),
    CONSTRAINT ck_prompt_version CHECK (version >= 1)
);

-- Exactly one ACTIVE version per tenant per prompt, enforced by the database. Even a bug in the
-- promotion code cannot produce two, because the second UPDATE fails.
CREATE UNIQUE INDEX uq_prompt_active ON prompt_template (tenant_id, prompt_id) WHERE status = 'ACTIVE';

-- Immutability. Unlike the ledger's silent rules, this raises: a rejected edit to a prompt should
-- be loud, because the caller believes they changed something that an evaluation was tied to.
CREATE FUNCTION prompt_template_guard() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'prompt_template rows are never deleted (prompt %, version %)', OLD.prompt_id, OLD.version
            USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    IF NEW.id                  IS DISTINCT FROM OLD.id
       OR NEW.tenant_id           IS DISTINCT FROM OLD.tenant_id
       OR NEW.prompt_id           IS DISTINCT FROM OLD.prompt_id
       OR NEW.version             IS DISTINCT FROM OLD.version
       OR NEW.checksum            IS DISTINCT FROM OLD.checksum
       OR NEW.system_prompt       IS DISTINCT FROM OLD.system_prompt
       OR NEW.user_template       IS DISTINCT FROM OLD.user_template
       OR NEW.variable_schema     IS DISTINCT FROM OLD.variable_schema
       OR NEW.generation_settings IS DISTINCT FROM OLD.generation_settings
       OR NEW.created_by          IS DISTINCT FROM OLD.created_by
       OR NEW.created_at          IS DISTINCT FROM OLD.created_at THEN
        RAISE EXCEPTION 'prompt_template content is immutable (prompt %, version %); register a new version',
            OLD.prompt_id, OLD.version
            USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_prompt_template_guard
    BEFORE UPDATE OR DELETE ON prompt_template
    FOR EACH ROW EXECUTE FUNCTION prompt_template_guard();

CREATE INDEX idx_prompt_tenant ON prompt_template (tenant_id, prompt_id, version DESC);

-- Outbox: written in the same transaction as the fact it reports. Nothing publishes it until the
-- relay arrives in Phase 8; rows written from now on are already in place when it does.
-- event_type and correlation_id are stored columns because the envelope needs them and the relay
-- should not have to dig them out of the payload.
CREATE TABLE outbox_event (
    id               UUID          PRIMARY KEY,
    tenant_id        VARCHAR(64)   NOT NULL,
    aggregate_type   VARCHAR(64)   NOT NULL,
    aggregate_id     UUID          NOT NULL,
    topic            VARCHAR(128)  NOT NULL,
    event_type       VARCHAR(96)   NOT NULL,
    schema_version   INTEGER       NOT NULL,
    correlation_id   UUID,
    payload          JSONB         NOT NULL,   -- identifiers and numbers only
    created_at       TIMESTAMPTZ   NOT NULL,
    published_at     TIMESTAMPTZ,              -- durable publish marker (Phase 8)
    publish_attempts INTEGER       NOT NULL DEFAULT 0,
    last_error       TEXT
);

CREATE INDEX idx_outbox_unpublished ON outbox_event (created_at) WHERE published_at IS NULL;
CREATE INDEX idx_outbox_poison      ON outbox_event (publish_attempts)
    WHERE published_at IS NULL AND publish_attempts >= 5;
CREATE INDEX idx_outbox_aggregate   ON outbox_event (tenant_id, aggregate_id);

-- Audit trail for registry actions. Append-only like the ledger.
CREATE TABLE audit_event (
    id          UUID          PRIMARY KEY,
    tenant_id   VARCHAR(64)   NOT NULL,
    actor       VARCHAR(128)  NOT NULL,
    action      VARCHAR(48)   NOT NULL,
    target_type VARCHAR(32)   NOT NULL,
    target_id   VARCHAR(160)  NOT NULL,
    details     JSONB         NOT NULL,   -- ids, versions, checksums, reason codes; never prompt text
    created_at  TIMESTAMPTZ   NOT NULL
);

CREATE INDEX idx_audit_tenant_time ON audit_event (tenant_id, created_at DESC);
CREATE INDEX idx_audit_target      ON audit_event (tenant_id, target_type, target_id);

CREATE RULE audit_no_update AS ON UPDATE TO audit_event DO INSTEAD NOTHING;
CREATE RULE audit_no_delete AS ON DELETE TO audit_event DO INSTEAD NOTHING;

-- Phase 3: capability catalogue and versioned pricing.
--
-- Deviations from the first draft of SCHEMA_DESIGN.md section 7, recorded there:
--   * the supports_streaming / supports_tools / supports_schema booleans are dropped; capabilities[]
--     is the single source, so the two can never disagree;
--   * token_encoding is added, because the pre-call estimate must use the model's own tokeniser.

CREATE TABLE model_descriptor (
    model_key          VARCHAR(128)  PRIMARY KEY,
    provider           VARCHAR(32)   NOT NULL,
    provider_model_id  VARCHAR(128)  NOT NULL,
    capabilities       TEXT[]        NOT NULL,
    context_window     INTEGER       NOT NULL,
    max_output         INTEGER       NOT NULL,
    region             VARCHAR(32)   NOT NULL,
    lifecycle          VARCHAR(24)   NOT NULL,
    fallback_eligible  BOOLEAN       NOT NULL,
    token_encoding     VARCHAR(32)   NOT NULL,
    CONSTRAINT ck_model_provider  CHECK (provider IN ('STUB', 'OPENAI', 'BEDROCK')),
    CONSTRAINT ck_model_lifecycle CHECK (lifecycle IN ('ACTIVE', 'DEPRECATED', 'RETIRED')),
    CONSTRAINT ck_model_caps      CHECK (capabilities <@ ARRAY['CHAT', 'JSON_SCHEMA_OUTPUT', 'TOOL_CALLING',
                                         'STREAMING', 'LONG_CONTEXT', 'EMBEDDING']::text[]),
    CONSTRAINT ck_model_limits    CHECK (context_window > 0 AND max_output > 0 AND max_output <= context_window)
);

CREATE TABLE price_entry (
    id                   UUID          PRIMARY KEY,
    model_key            VARCHAR(128)  NOT NULL REFERENCES model_descriptor (model_key),
    pricing_version      VARCHAR(32)   NOT NULL,
    region               VARCHAR(32)   NOT NULL,
    input_per_1k         NUMERIC(18,8) NOT NULL,
    output_per_1k        NUMERIC(18,8) NOT NULL,
    cached_input_per_1k  NUMERIC(18,8),
    effective_from       TIMESTAMPTZ   NOT NULL,
    CONSTRAINT uq_price         UNIQUE (model_key, pricing_version, region),
    CONSTRAINT ck_price_amounts CHECK (input_per_1k >= 0 AND output_per_1k >= 0
                                       AND (cached_input_per_1k IS NULL OR cached_input_per_1k >= 0))
);

CREATE INDEX idx_price_lookup ON price_entry (model_key, region, effective_from DESC);

-- Prices are never edited or deleted. A ledger row priced under a version must stay explainable
-- after the price moves, so a change is a new row with a new pricing_version. Raise, not ignore:
-- a silent no-op would let a "price fix" appear to succeed.
CREATE FUNCTION price_entry_guard() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'price_entry rows are immutable (model %, version %); add a new pricing_version',
        OLD.model_key, OLD.pricing_version;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_price_entry_guard
    BEFORE UPDATE OR DELETE ON price_entry
    FOR EACH ROW EXECUTE FUNCTION price_entry_guard();

-- Seed catalogue.
--
-- The stub models are the development loop: zero price, region 'local', usable with no key.
-- stub-echo-b exists so the routing order can be exercised without a real provider.
--
-- The OpenAI row carries the provider's published list price for gpt-4o-mini at the time this was
-- written (USD per 1M tokens: 0.15 input, 0.075 cached input, 0.60 output), stored per 1k. It is
-- configuration copied from a public price page, not a measurement, and it may be out of date:
-- check the provider's pricing page before relying on any cost figure. A change ships as a new
-- pricing_version in a new migration; this row is never edited.
INSERT INTO model_descriptor (model_key, provider, provider_model_id, capabilities, context_window, max_output,
                              region, lifecycle, fallback_eligible, token_encoding)
VALUES ('stub-echo',          'STUB',   'stub-echo',   ARRAY['CHAT', 'STREAMING'], 128000, 4096,  'local',
        'ACTIVE', TRUE, 'o200k_base'),
       ('stub-echo-b',        'STUB',   'stub-echo-b', ARRAY['CHAT', 'STREAMING'], 128000, 4096,  'local',
        'ACTIVE', TRUE, 'o200k_base'),
       ('openai-gpt-4o-mini', 'OPENAI', 'gpt-4o-mini', ARRAY['CHAT'],              128000, 16384, 'global',
        'ACTIVE', FALSE, 'o200k_base');

INSERT INTO price_entry (id, model_key, pricing_version, region, input_per_1k, output_per_1k, cached_input_per_1k,
                         effective_from)
VALUES ('0b6f1c1e-0000-4000-8000-000000000001', 'stub-echo',   'stub-0', 'local', 0, 0, 0, '2026-01-01T00:00:00Z'),
       ('0b6f1c1e-0000-4000-8000-000000000002', 'stub-echo-b', 'stub-0', 'local', 0, 0, 0, '2026-01-01T00:00:00Z'),
       ('0b6f1c1e-0000-4000-8000-000000000003', 'openai-gpt-4o-mini', 'openai-list-2024-07', 'global',
        0.00015000, 0.00060000, 0.00007500, '2024-07-18T00:00:00Z');

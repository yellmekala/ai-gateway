-- Plan 13.2 (ADR-20): data-sensitivity routing.
--
-- model_descriptor.max_sensitivity: the highest level a model may receive. Existing rows become INTERNAL, so
-- nothing is cleared for RESTRICTED data by accident; clearing a model is a deliberate data change.
-- "Cleared" is a catalogue declaration, not a verification of where the model is hosted.
ALTER TABLE model_descriptor
    ADD COLUMN max_sensitivity VARCHAR(16) NOT NULL DEFAULT 'INTERNAL'
        CONSTRAINT ck_model_sensitivity CHECK (max_sensitivity IN ('PUBLIC', 'INTERNAL', 'RESTRICTED'));

-- invocation_ledger.data_sensitivity: the level only, never what was detected. Nullable: a row written before
-- the request was classified (a conflicting key, an idempotent replay, a rate refusal that writes no row) has none.
-- Added on the partitioned parent, so every partition carries it. Written once with the row; the ledger stays
-- append-only.
ALTER TABLE invocation_ledger
    ADD COLUMN data_sensitivity VARCHAR(16)
        CONSTRAINT ck_ledger_sensitivity CHECK (data_sensitivity IS NULL
                                                OR data_sensitivity IN ('PUBLIC', 'INTERNAL', 'RESTRICTED'));

-- The stub's second profile: a model that stands for one inside the network boundary (a local model, or a
-- private endpoint). It is the only seeded model cleared for RESTRICTED. fallback_eligible is FALSE on purpose:
-- a PUBLIC call must never fail over onto the private model just because the public ones are down, so the
-- existing failure demonstrations keep their meaning. A RESTRICTED call reaches it as its first choice.
INSERT INTO model_descriptor (model_key, provider, provider_model_id, capabilities, context_window, max_output,
                              region, lifecycle, fallback_eligible, token_encoding, max_sensitivity)
VALUES ('stub-private', 'STUB', 'stub-private', ARRAY['CHAT', 'STREAMING'], 128000, 4096, 'local',
        'ACTIVE', FALSE, 'o200k_base', 'RESTRICTED');

INSERT INTO price_entry (id, model_key, pricing_version, region, input_per_1k, output_per_1k, cached_input_per_1k,
                         effective_from)
VALUES ('0b6f1c1e-0000-4000-8000-000000000021', 'stub-private', 'stub-0', 'local', 0, 0, 0,
        '2026-01-01T00:00:00Z');

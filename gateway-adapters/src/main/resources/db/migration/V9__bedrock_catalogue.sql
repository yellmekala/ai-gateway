-- Phase 11.1: the second provider. A catalogue row and a price row, nothing else (ADR-10's criterion).
--
-- Amazon Nova Micro on Bedrock, on-demand, us-east-1. Chosen because it is the cheapest text model on Bedrock
-- at the time of writing, which keeps the 11.9 comparison inside a small spend cap when it is approved.
-- CHAT only: the adapter does not stream (ADR-15). fallback_eligible is FALSE until the comparison has run.
--
-- The price is the provider's published list price (USD per 1M tokens: 0.035 input, 0.14 output), stored per 1k.
-- It is configuration copied from a public price page, not a measurement, and it may be out of date: check the
-- Bedrock pricing page before relying on any cost figure. A change ships as a new pricing_version in a new
-- migration. No cached-input price is set: Nova's cache-read price applies only with explicit cache points,
-- which this adapter never sends, so a cached-token count would be priced as ordinary input.
--
-- token_encoding: Amazon does not publish Nova's tokeniser in a form jtokkit reads. o200k_base is an estimate
-- for the pre-call reservation only; settlement uses Bedrock's reported usage (ADR-15).
INSERT INTO model_descriptor (model_key, provider, provider_model_id, capabilities, context_window, max_output,
                              region, lifecycle, fallback_eligible, token_encoding)
VALUES ('bedrock-nova-micro', 'BEDROCK', 'amazon.nova-micro-v1:0', ARRAY['CHAT'], 128000, 10000, 'us-east-1',
        'ACTIVE', FALSE, 'o200k_base');

INSERT INTO price_entry (id, model_key, pricing_version, region, input_per_1k, output_per_1k, cached_input_per_1k,
                         effective_from)
VALUES ('0b6f1c1e-0000-4000-8000-000000000011', 'bedrock-nova-micro', 'bedrock-list-2024-12', 'us-east-1',
        0.00003500, 0.00014000, NULL, '2024-12-03T00:00:00Z');

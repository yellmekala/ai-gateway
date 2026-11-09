-- Phase 7: the OpenAI adapter can stream, so the catalogue says so.
--
-- A streamed call routes only to a model whose capabilities include STREAMING. The stub models already
-- have it; the OpenAI row was seeded with CHAT only, because the adapter threw "not yet" for a stream.
-- This is a catalogue fact changing because the adapter changed, in the same release. The row is not
-- price data, so it is not covered by the price_entry guard; it is changed here, in a migration, never
-- by an application path.
UPDATE model_descriptor
SET capabilities = ARRAY['CHAT', 'STREAMING']
WHERE model_key = 'openai-gpt-4o-mini'
  AND NOT ('STREAMING' = ANY (capabilities));

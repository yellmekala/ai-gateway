-- Plan 13.1: time to first token on a streamed call, in milliseconds from provider send to the first content chunk.
--
-- Nullable: every non-streamed row, and a stream that ended before its first chunk, has none. Added on the
-- partitioned parent, so existing partitions and every partition created later carry it. The ledger stays
-- append-only: the column is written once, with the row, and never updated.
ALTER TABLE invocation_ledger
    ADD COLUMN first_token_ms INTEGER CHECK (first_token_ms IS NULL OR first_token_ms >= 0);

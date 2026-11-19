-- D1.3.1 (ADR-24): tool calling through the gateway. The gateway forwards tools and returns tool calls; it never
-- runs a tool. Nothing in this migration can hold a tool's arguments or a tool's result.

-- 1. The ledger records which agent run a step belongs to, the tool names offered and called, how many calls the
--    model asked for, and why the model stopped. Names are identifiers from the client's allow-list
--    ([A-Za-z0-9_-]{1,64}), comma-joined, sorted, distinct; the CHECKs refuse anything else, so free text cannot
--    reach these columns. At most 16 names of 64 characters plus separators: 1040 characters.
--    Added on the partitioned parent, so every partition carries them. Written once with the row; the ledger stays
--    append-only.
ALTER TABLE invocation_ledger
    ADD COLUMN agent_run_id       VARCHAR(128)
        CONSTRAINT ck_ledger_agent_run CHECK (agent_run_id IS NULL OR agent_run_id ~ '^[A-Za-z0-9._:-]{8,128}$'),
    ADD COLUMN tools_offered       VARCHAR(1040)
        CONSTRAINT ck_ledger_tools_offered CHECK (tools_offered IS NULL
                                                  OR tools_offered ~ '^[A-Za-z0-9_-]{1,64}(,[A-Za-z0-9_-]{1,64})*$'),
    ADD COLUMN tools_offered_count SMALLINT
        CONSTRAINT ck_ledger_tools_offered_count CHECK (tools_offered_count IS NULL
                                                        OR tools_offered_count BETWEEN 0 AND 16),
    ADD COLUMN tools_called        VARCHAR(1040)
        CONSTRAINT ck_ledger_tools_called CHECK (tools_called IS NULL
                                                 OR tools_called ~ '^[A-Za-z0-9_-]{1,64}(,[A-Za-z0-9_-]{1,64})*$'),
    ADD COLUMN tool_calls_count    SMALLINT
        CONSTRAINT ck_ledger_tool_calls_count CHECK (tool_calls_count IS NULL OR tool_calls_count >= 0),
    ADD COLUMN finish_reason       VARCHAR(16)
        CONSTRAINT ck_ledger_finish_reason CHECK (finish_reason IS NULL OR finish_reason IN
                                                  ('STOP', 'LENGTH', 'CONTENT_FILTER', 'TOOL_CALLS', 'OTHER'));

CREATE INDEX idx_ledger_agent_run ON invocation_ledger (tenant_id, agent_run_id, created_at)
    WHERE agent_run_id IS NOT NULL;

-- 2. Per-run counters for the step limit and the run token budget, keyed by tenant and the caller's run id.
--    Postgres, like the budget (ADR-11): a step is admitted by one conditional upsert, and tokens are added in the
--    transaction that writes the step's ledger row. Counters only; no text.
CREATE TABLE agent_run_usage (
    tenant_id     VARCHAR(64)   NOT NULL,
    agent_run_id  VARCHAR(128)  NOT NULL,
    steps         INTEGER       NOT NULL DEFAULT 0 CHECK (steps >= 0),
    tokens        BIGINT        NOT NULL DEFAULT 0 CHECK (tokens >= 0),
    created_at    TIMESTAMPTZ   NOT NULL,
    updated_at    TIMESTAMPTZ   NOT NULL,
    PRIMARY KEY (tenant_id, agent_run_id)
);

CREATE INDEX idx_agent_run_updated ON agent_run_usage (updated_at);

-- 3. The capability catalogue: which models may take tools. TOOL_CALLING has been an allowed capability value since
--    V3; it is declared here, per model, as the routing flag. A model without it is never sent a tool step
--    (422 TOOLS_NOT_SUPPORTED when no model has it). Capabilities change by migration, never by endpoint.
--    gpt-4o-mini and Nova Micro both document tool use (chat completions tools; Converse toolConfig). The stub
--    models take scripted tool calls in tests.
UPDATE model_descriptor
   SET capabilities = array_append(capabilities, 'TOOL_CALLING')
 WHERE model_key IN ('stub-echo', 'stub-echo-b', 'stub-private', 'openai-gpt-4o-mini', 'bedrock-nova-micro')
   AND NOT ('TOOL_CALLING' = ANY (capabilities));

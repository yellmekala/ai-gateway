# Plan 11.8 golden path, stand-in consumer, 2026-11-12T04:59:56Z

Demo stack (deploy/compose.yaml, default profile, stub provider), tenant `tenant-sibling-1794459583` from a dev token. Three calls by
`examples/sibling-consumer` (Spring AI ChatModel backed by the gateway), then the same three keys again (replays),
then the same keys with a different body (refused, IDEMPOTENCY_KEY_REUSED). Rows read back from GET /api/v1/invocations.

| step | invocation | status | model | provider | in | out | cost USD |
|---|---|---|---|---|---|---|---|
| CLASSIFICATION | 96b36ce6-a1fb-4598-881d-36c369c6b578 | OK | stub-echo | STUB | 29 | 9 | 0.0 |
| EXTRACTION | 55097720-dc75-4f84-bf70-a8a5fd0b44f2 | OK | stub-echo | STUB | 23 | 9 | 0.0 |
| SUMMARY | e04f5302-bce2-4d22-9a61-1a36c6347a42 | OK | stub-echo | STUB | 23 | 9 | 0.0 |

Ledger rows for the tenant:
OK | CLASSIFICATION | stub-echo | STUB | 0.00000000
OK | EXTRACTION | stub-echo | STUB | 0.00000000
OK | SUMMARY | stub-echo | STUB | 0.00000000
IDEMPOTENT_REPLAY | CLASSIFICATION | stub-echo | STUB | 0.00000000
IDEMPOTENT_REPLAY | EXTRACTION | stub-echo | STUB | 0.00000000
IDEMPOTENT_REPLAY | SUMMARY | stub-echo | STUB | 0.00000000

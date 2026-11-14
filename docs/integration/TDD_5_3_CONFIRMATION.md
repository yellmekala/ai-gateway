# Platform TDD §5.3 checked against the gateway (plan Q0.3)

Facts only. Checked against gateway commit `4d7966d` plus the new `GatewayLedgerIT` (this increment).
"Row" means one `invocation_ledger` row for the call. Source for every code: `gateway-api/.../invocation/InvocationService.java`
(line numbers below) unless stated. Test results: `GatewayLedgerIT` 7 tests, 0 failures, run locally 2026-11-14 (stub provider).

## Table rows: confirmed or changed

| TDD §5.3 row | Verdict | Evidence (code, test) |
|---|---|---|
| `200` → row yes | confirmed | many; `GatewayLedgerIT.budgetBlockWritesOneRow` counts one row per call |
| `200 IDEMPOTENT_REPLAY` → new row with `replayOf` | confirmed | `InvocationService.java:786,796`; `IdempotencyRaceIT` (`replayOf`), `SensitivityRoutingIT.replayRowHasNoLevel` |
| `409 IDEMPOTENCY_IN_PROGRESS` → no row | confirmed (now tested) | `:744,755` throw before any `finish`; `GatewayLedgerIT.inProgressWritesNoRow`. No `Retry-After` header |
| `409 IDEMPOTENCY_UNKNOWN_OUTCOME` → earlier row | confirmed (now tested) | `:757`; no new row, the error carries the earlier row's id as `invocationId`; `GatewayLedgerIT.unknownOutcomeConflictWritesNoRow`, `UnknownOutcomeIT` |
| `503 NOT_SENT` / `RETRYABLE_FAILURE` / `OVERLOADED` / `MODEL_UNAVAILABLE` → row yes, retry-safe | confirmed | `:886-891` (`Retry-After` 5, or 1 for OVERLOADED); key released (`IdempotencyPolicy.java:66`). `GatewayLedgerIT.providerFailuresWriteOneRow` (NOT_SENT, RETRYABLE), `ConcurrencyIsolationIT` (OVERLOADED, MODEL_UNAVAILABLE). For RETRYABLE_FAILURE the gateway has already retried inside the call (2 attempts in CI log) |
| `429 RATE_LIMITED` → no row | confirmed | `:243`, before the key is claimed; `RateLimitIT.burstThenRefusal` (no ledger row, no idempotency row, `Retry-After`) |
| `429 TENANT_CONCURRENCY_LIMIT` → row yes (`NOT_SENT`) | confirmed | `:355-362` (`Retry-After` 1), key released; `LedgerCompletenessTest:377`, `ConcurrencyIsolationIT` |
| `429 BUDGET_BLOCKED` → row yes, no retry | confirmed (now exactly-one tested) | `:695-701` (`Retry-After` = seconds to reset, min 1); `ReservationSequenceIT`, `GatewayLedgerIT.budgetBlockWritesOneRow`. Key is released, so a same-key call after the reset would run: "no retry" is the caller's rule, not the gateway's |
| `503 GOVERNANCE_UNAVAILABLE` → row yes | confirmed | `:705-714` (`Retry-After` 5), `execution_certainty = NOT_EXECUTED`; `ProjectionFailureIT` |
| `504 UNKNOWN_OUTCOME` → row yes, never retried | confirmed | `:899`; `UnknownOutcomeIT`, `ChatEndpointIT.failurePathWritesLedger`, `GatewayLedgerIT` |
| `422 RISK_BLOCKED` → row yes | confirmed (now exactly-one tested) | `:684-692`; `SecurityAuditIT.block`, `GatewayLedgerIT.riskBlockWritesOneRow` |
| `422 SENSITIVITY_BLOCKED` → row yes | confirmed | `:671-682`; `RestrictedNeverReachesPublicModelIT.privateModelDownIsARefusalNotAFailover` asserts exactly one row |
| `422 IDEMPOTENCY_KEY_REUSED` → no row | confirmed (now tested) | `:761`; `GatewayLedgerIT.keyReuseWritesNoRow` |
| `400` / `401` / `403` → no row | confirmed (now tested) | `GatewayLedgerIT.authAndSchemaRejectionsWriteNoRow`: no ledger row and no idempotency record for the tenant or key |
| `413` → no row | confirmed | `RequestSizeLimitIT.declaredLengthTooLarge`; body cap 262,144 bytes (`application.yml:119`), checked before authentication |
| `502 PROVIDER_CONTRACT_FAILURE` → row yes | confirmed (now tested over HTTP) | `:896`; `GatewayLedgerIT.providerFailuresWriteOneRow`. Key is released only when the provider rejected the request without running it (`IdempotencyPolicy.java:55-60`), otherwise it is completed |
| `503 NO_ELIGIBLE_MODEL` → row yes | **changed (wording)**; row confirmed in code, no HTTP test | `:284-292`: the ledger row has status `PROVIDER_CONTRACT_FAILURE`, `NOT_EXECUTED`, not a status named `NO_ELIGIBLE_MODEL`; the key is released. Not reachable over HTTP with the shipped catalogue (256 KiB body cap < 128,000-token window), so only core-level tests (`CatalogueTest.noneEligible`, `.contextWindow`). UNVERIFIED over HTTP |

## Changes to paste into the platform TDD
1. NO_ELIGIBLE_MODEL: say "ledger status `PROVIDER_CONTRACT_FAILURE`, certainty `NOT_EXECUTED`; HTTP 503 code `NO_ELIGIBLE_MODEL`".
2. Add that `IDEMPOTENCY_IN_PROGRESS` carries no `Retry-After`; the caller picks its own delay.
3. Add that `409 IDEMPOTENCY_UNKNOWN_OUTCOME` returns the earlier row's id as `invocationId`.
4. Add `Retry-After` values: BUDGET_BLOCKED seconds to reset; GOVERNANCE_UNAVAILABLE 5; NOT_SENT, RETRYABLE_FAILURE, MODEL_UNAVAILABLE 5; OVERLOADED 1; TENANT_CONCURRENCY_LIMIT 1; RATE_LIMITED from the limiter.
5. The table omits codes the gateway can return on `/chat`: `400 INVALID_REQUEST`, `400 MISSING_HEADER`, `401 UNAUTHENTICATED`, `403 FORBIDDEN`, and, only when the request uses a registry prompt, `404 PROMPT_NOT_FOUND` and `500 PROMPT_INTEGRITY_FAILURE` (`InvocationService.java:723,728`). Stream-only: `503 STREAM_CAPACITY`, `504 PARTIAL_STREAM`.
6. The §5.4 ledger rule is confirmed as written, including the three codes refused with no row (RATE_LIMITED, IDEMPOTENCY_IN_PROGRESS, IDEMPOTENCY_KEY_REUSED). The test the TDD calls `GatewayLedgerIT` now exists in the gateway at `gateway-api/src/test/java/com/explore/aigateway/api/invocation/GatewayLedgerIT.java`.

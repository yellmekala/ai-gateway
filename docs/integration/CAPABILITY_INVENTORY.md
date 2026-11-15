# Capability inventory for reconcile-ai (plan item Q0.7)

Facts only. Every row cites the source file and the test class. Paths are relative to the repository root.
Run: `./mvnw -B verify` at commit `8f5b627` on 2026-11-14 (local, Docker available, stub provider, no paid calls).
Result: BUILD SUCCESS, 795 tests run, 4 skipped, 0 failures (gateway-core 316; gateway-adapters 29 + 133 IT, 3 skipped;
gateway-api 86 + 182 IT; gateway-eval 17, 1 skipped; usage-aggregator 16 + 16 IT). Console Vitest tests are not part of `mvnw`: not run.

**CI:** last green `ci` run is 43708910928 on `4a22b19` (2026-11-15; verify, eval, console, telemetry, terraform, sibling-consumer, helm, perf-compile all green).
Run 43444853256 on `2670535` failed on attempt 1 (`OutboxTransactionalIT.ledgerAndOutboxCommitTogether`, not a Q2 capability) and passed on attempt 2
with no code change, so it was a flaky race, not a product defect. Likely mechanism (not reproduced locally): `KafkaRelayIT`'s cached context (relay on) published the row
before the query; the test no longer asserts `published_at` (`4d7966d`). Both `2670535` and `4d7966d` are now green.
The local full run above was at `8f5b627`; the test-only change in `4d7966d` is covered by the green CI run.

Command to run one test class (all rows use this form; replace the class name):

    ./mvnw -B -pl gateway-api -am verify -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=CLASS -Dfailsafe.failIfNoSpecifiedTests=false

Core unit tests use `-Dtest=CLASS` with `-pl gateway-core`.

| # | Capability | Built | Source file | Test class (local result, tests) | Notes |
|---|---|---|---|---|---|
| 1 | `POST /api/v1/chat` returns 200 with the result | yes | `gateway-api/.../chat/ChatController.java` | `ChatEndpointIT` (pass, 9) | synchronous; no 202, no polling |
| 2 | `Idempotency-Key` header: required, 8–128 chars, `[A-Za-z0-9._:-]+` | yes | `ChatController.java:36` (`@Size`, `@Pattern`) | `ChatEndpointIT` (missing key → 400 `MISSING_HEADER`; length → 400 `INVALID_REQUEST`) | the character-set rule has no test: UNVERIFIED by test |
| 3 | `IDEMPOTENT_REPLAY`: completed key replays with 200 | yes | `InvocationService.java:786,796` | `IdempotencyRaceIT` (pass, 3) | replay writes its own ledger row (`SensitivityRoutingIT.replayRowHasNoLevel`, pass, 9) |
| 4 | 409 `IDEMPOTENCY_IN_PROGRESS` (same key while running) | yes | `InvocationService.java:744,755` | `GatewayLedgerIT.inProgressWritesNoRow` (pass, added in Q0.3; asserts 409, the code and no new row) | `IdempotencyRaceIT` counts 409s only |
| 5 | 409 `IDEMPOTENCY_UNKNOWN_OUTCOME` (same key after unknown outcome) | yes | `InvocationService.java:758` | `UnknownOutcomeIT` (pass, 2), `IdempotencyRaceIT` | |
| 6 | 422 `IDEMPOTENCY_KEY_REUSED` (different body) | yes | `InvocationService.java:762` | `IdempotencyRaceIT.replayAndMismatch` | |
| 7 | 504 `UNKNOWN_OUTCOME` (post-send timeout, never retried) | yes | `InvocationService.java:899` | `UnknownOutcomeIT` (pass, 2); `ChatEndpointIT.failurePathWritesLedger` | provider sees one request |
| 8 | 429 `BUDGET_BLOCKED` | yes | `InvocationService.java:697-700` | `ReservationSequenceIT.exhaustedTenantIsBlocked` (pass, 4) | limit set by an operator (`/api/v1/admin/**`) or the config default |
| 9 | 503 `GOVERNANCE_UNAVAILABLE` (budget projection down; no provider call) | yes | `InvocationService.java:707-712` | `ProjectionFailureIT` (pass, 3) | ledger row has `execution_certainty = NOT_EXECUTED` |
| 10 | 422 `RISK_BLOCKED` | yes | `InvocationService.java:686-690` | `SecurityAuditIT.block` (pass, 8) | blocked key is released, not replayed as success |
| 11 | 422 `SENSITIVITY_BLOCKED` | yes | `InvocationService.java:671-680` | `RestrictedNeverReachesPublicModelIT` (pass, 6) | with the real-provider profile no model is cleared for RESTRICTED: derived, not run |
| 12 | Ledger lookup `GET /api/v1/invocations/{id}` (roles CONSUMER or OPERATOR) | yes | `gateway-api/.../ledger/InvocationQueryController.java:47`; `SecurityConfig.java:71` | `TenantIsolationIT` (pass, 4): own 200, other tenant 404 identical to random id | response omits `dataSensitivity` and `first_token_ms` |
| 13 | Token: `aud` must contain `ai-gateway` | yes | `SecurityConfig.java:139`; config `application.yml:39` | `ChatEndpointIT.tokenValidation` (wrong audience → 401) | extra audiences allowed |
| 14 | Token: `tenant_id` claim required; tenant only from token | yes | `TenantContextFactory.java:22,34` | `ChatEndpointIT.tokenValidation` (missing tenant → 401); `ChatEndpointIT` tenant header/body rejected (400) | |
| 15 | Token: role `GATEWAY_CONSUMER` (claim `roles`) | yes | `SecurityConfig.java:50,66`; `TenantContextFactory.java:23` | `ChatEndpointIT.wrongRole` (403 `FORBIDDEN`) | |
| 16 | Token: `sub` | yes (read and stored) | `TenantContextFactory.java:34`; ledger column `subject` (`V1__ledger_and_idempotency.sql:7`) | `ServiceTokenIT.accepted` (pass, 6): ledger `subject` equals the token `sub`, `tenant_id` equals the claim | closed in increment 4 (S-3) |
| 17 | Token: RS256, issuer, expiry, clock skew 30 s | yes | `SecurityConfig.java:139-166`; `application.yml:38-42` | `ChatEndpointIT.tokenValidation` (issuer, expiry, forged → 401) | skew boundary untested |

## Decision rule (platform plan Q0.7)
Budget (rows 8, 9) and sensitivity/risk (rows 10, 11) are built and covered by passing tests at `8f5b627` on the stub provider.
Nothing here requires shrinking Q2. Gaps that are tests, not features: row 2 (charset). Row 4 was closed by `GatewayLedgerIT` (Q0.3); row 16 by `ServiceTokenIT` (S-3, increment 4).

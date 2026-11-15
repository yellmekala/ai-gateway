# ai-gateway — integration-prep features and how to test them (as of 2026-11-15)

Companion to `ai-gateway_implementation_status.md`. Covers only what was added for the platform integration
(Q0.2, Q0.7, Q0.3, S-3). Every result below is from a real local run on 2026-11-14/15, stub provider, Docker
Desktop, Testcontainers Postgres and Redis. Nothing here calls a paid provider or a real identity provider.

Run one class:

```bash
./mvnw -B -q -pl gateway-api -am verify -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false \
  -Dit.test=<Class> -Dfailsafe.failIfNoSpecifiedTests=false
# counts: grep -o 'tests="[0-9]*" errors="[0-9]*" skipped="[0-9]*" failures="[0-9]*"' gateway-api/target/failsafe-reports/TEST-*<Class>.xml
```

## 1. Ledger rows per refusal (Q0.3, platform TDD §5.3 / §5.4)

Test: `gateway-api/src/test/java/com/explore/aigateway/api/invocation/GatewayLedgerIT.java` (7 cases).
Doc: `docs/integration/TDD_5_3_CONFIRMATION.md` (per-row verdicts and the six wording changes the platform TDD needs).

| Case | What it sends | Expect | Ledger rows |
|---|---|---|---|
| `budgetBlockWritesOneRow` | operator sets a 60-token budget, then chats until 429 | `BUDGET_BLOCKED` | one row for the blocked call, status `BUDGET_BLOCKED` |
| `riskBlockWritesOneRow` | injection phrasing plus a card number | 422 `RISK_BLOCKED` | one row |
| `authAndSchemaRejectionsWriteNoRow` | no token; wrong role; `tenantId` in body; no key; short key | 401 / 403 / 400 / 400 / 400 | none, and no idempotency record |
| `keyReuseWritesNoRow` | same key, different body | 422 `IDEMPOTENCY_KEY_REUSED` | still one |
| `inProgressWritesNoRow` | same key while the first is in flight | 409 `IDEMPOTENCY_IN_PROGRESS` | still one |
| `unknownOutcomeConflictWritesNoRow` | `[[stub:fail=UNKNOWN]]`, then same key again | 504 then 409 `IDEMPOTENCY_UNKNOWN_OUTCOME` | one, status `UNKNOWN_OUTCOME` |
| `providerFailuresWriteOneRow` | `[[stub:fail=NOT_SENT]]`, `RETRYABLE`, `CONTRACT` | 503, 503, 502 | three, one per call |

Result 2026-11-14: 7 run, 0 failures, 0 errors (commit `cdddbac`).

Not testable over HTTP: 503 `NO_ELIGIBLE_MODEL`. The 256 KiB body cap keeps any input under the stub models'
128,000-token window.

## 2. Service-account tokens from a shared realm (S-3)

Test: `gateway-api/src/test/java/com/explore/aigateway/api/security/ServiceTokenIT.java` (7 cases).
Doc: `docs/integration/SERVICE_TOKEN_READINESS.md` (config, claims read, realm mapper checklist, open points).

How it works: the test starts a local HTTP server that publishes a JWK set and points the gateway at it with
`gateway.security.jwk-set-uri` (an `ApplicationContextInitializer`, because the base class's PEM dynamic
property cannot be overridden by a subclass). Tokens carry a realm-style issuer, a UUID `sub`, `azp`, `scope`,
`preferred_username`, `realm_access`, `tenant_id`, `aud` and a top-level `roles` array, signed RS256 with `kid`.

| Case | Token | Expect |
|---|---|---|
| `accepted` | `aud ["ai-gateway"]`, `roles ["GATEWAY_CONSUMER"]` | 200; ledger `tenant_id` = claim, `subject` = `sub` |
| `lookupWithServiceToken` | same token reads its invocation; another tenant reads it | 200; 404 |
| `singleStringAudience` | `aud "ai-gateway"` as a string | 200 |
| `audienceMustContainTheGateway` | `aud ["eka-api"]`; then `["eka-api","ai-gateway"]` | 401 `UNAUTHENTICATED`, no ledger row; 200 |
| `rolesMustBeATopLevelClaim` | roles only under `realm_access.roles` | 403 `FORBIDDEN` |
| `unknownSigningKey` | signed by a key the JWK set does not publish | 401 |
| `missingExpiryIsRejected` | no `exp` claim | 401 `UNAUTHENTICATED`, no ledger row |

Result 2026-11-15: 7 run, 0 failures, 0 errors (6 at `89db71d`; the seventh added with the `exp`-required change).

Findings for the platform: a token with no `exp` was accepted until the `exp`-required validator landed (2026-11-15); `aud` is a
"contains" check, so a multi-audience token is accepted by every listed service; roles must be a top-level claim.

## 3. By-hand check with a realm-shaped token (optional)

Start the gateway as in `docs/FEATURE_TESTING_GUIDE.md` §0 but with `GATEWAY_JWT_ISSUER` set to the realm
issuer and `GATEWAY_JWT_JWK_SET_URI` to its `certs` URL (leave `GATEWAY_JWT_PUBLIC_KEY_LOCATION` unset; exactly
one of the two is allowed). Then:

```bash
curl -s -X POST localhost:8080/api/v1/chat -H "Authorization: Bearer $SERVICE_TOKEN" \
  -H "Idempotency-Key: s3-manual-001" -H "Content-Type: application/json" \
  -d '{"taskClass":"SUMMARY","messages":[{"role":"USER","content":"hello"}]}'
```

Expect 200 with `invocationId`; `SELECT tenant_id, subject FROM invocation_ledger WHERE idempotency_key='s3-manual-001'`
shows the token's `tenant_id` and `sub`. Whether a real realm emits the claims in this shape is UNVERIFIED until
the platform's S-3 spike runs.

## 4. Consumer contract and JSON Schemas (increment 5)

Doc: `docs/integration/CONSUMER_CONTRACT.md` (request, headers, success and error fields, full error table with
ledger-row and `Retry-After` columns, caller retry rule). Schemas: `docs/integration/schemas/chat-request.v1.json`,
`chat-response.v1.json`, `error.v1.json` (draft 2020-12).

Test: `gateway-api/src/test/java/com/explore/aigateway/api/contract/ConsumerContractIT.java` (6 cases). It reads the
schemas from the repository and validates the gateway's real responses; a schema and a response drifting apart fails
the build. Dependency added: `com.networknt:json-schema-validator:1.5.1`, test scope in `gateway-api/pom.xml`.

| Case | Covers |
|---|---|
| `successAndReplay` | 200 `OK` with `X-Correlation-Id`; same key again → `IDEMPOTENT_REPLAY` with `replayOf` |
| `policyRefusals` | 422 `RISK_BLOCKED` and 429 `BUDGET_BLOCKED` (both carry `invocationId`; `Retry-After` ≥ 1) |
| `idempotencyConflicts` | 422 `IDEMPOTENCY_KEY_REUSED`; 409 `IDEMPOTENCY_IN_PROGRESS` without `Retry-After`; 504 then 409 `IDEMPOTENCY_UNKNOWN_OUTCOME` with the same `invocationId` |
| `providerFailures` | 503 `NOT_SENT` (`Retry-After: 5`), 503 `RETRYABLE_FAILURE`, 502 `PROVIDER_CONTRACT_FAILURE` |
| `rejectionsBeforeTheClaim` | 401, 403, 400 `MISSING_HEADER`, 400 `INVALID_REQUEST` (short key; empty messages; `tenantId` body field), 400 `TENANT_OVERRIDE_REJECTED` (tenant header) |
| `requestSchemaRejectsInvalidShapes` | the request schema refuses no input, both inputs, settings with a prompt, bad enums, unknown fields |

Result 2026-11-15: 6 run, 0 failures, 0 errors.

Finding while writing it: a `tenantId` **body** field is a 400 `INVALID_REQUEST` (unknown JSON property), while a
tenant **header or query parameter** is 400 `TENANT_OVERRIDE_REJECTED`. Both are refused; the codes differ.

## 5. Other changes in this work

- `OutboxTransactionalIT` no longer asserts `published_at IS NULL` (commit `4d7966d`): the relay context cached by
  `KafkaRelayIT` can publish the row in the same JVM. Caused one flaky CI failure (run 43444853256, passed on re-run).
- `docs/integration/CAPABILITY_INVENTORY.md`: 17 Q2 capabilities with source, test class and pass counts; last
  full local run 795 run, 4 skipped, 0 failures at `8f5b627`; last green CI run 43708910928 on `4a22b19` (2026-11-15, includes all five increments and the `exp`-required validator).
- Full local `./mvnw -B verify` on 2026-11-15 with increments 3, 4 and 5 in the tree (on top of `89db71d`): 814 run,
  0 failures, 0 errors, 4 skipped, 5 min 11 s.

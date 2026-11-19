# ai-gateway — integration-prep features and how to test them (as of 2026-11-16)

Companion to `ai-gateway_implementation_status.md`. Covers what was added for the platform integration: the
gateway side (Q0.2, Q0.7, Q0.3, S-3, consumer contract, `exp` required) and the consumer side in the reconcile-ai
repository (Q2.1, Q2.2, Q2.3). Every result below is from a real local run on 2026-11-14 to 2026-11-16, stub
provider, Docker Desktop, Testcontainers Postgres and Redis. Nothing here calls a paid provider or a real identity
provider. Sections 1 to 4 are tables of test cases; sections 5 to 10 add the real requests and responses.

**Reading order for an interview:** section 5 (the story and the questions you will be asked), then 6 to 9 (the
evidence behind each answer), then 10 (what is not done yet, so you say it before being asked).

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

## 5. What was built on 2026-11-15 and 2026-11-16, and how to explain it

**One-minute version.** reconcile-ai wants to send its model call through ai-gateway so the call is budgeted,
risk-checked and written to a ledger. The risk is paying twice for one call. So the caller sends a stable
idempotency key, retries at most once and only when the gateway says nothing reached the provider, and never
retries when the outcome is unknown. After an unknown outcome, the break cannot be re-run until a second person has
checked the gateway ledger. Each rule has a test that sends the real request and checks the real response.

| Date | Repo | What | Commit | CI run |
|---|---|---|---|---|
| 2026-11-15 | ai-gateway | tokens must carry `exp` (a token without it never expired) | `4a22b19` | `ci` 43708910928 success |
| 2026-11-15 | ai-gateway | consumer contract, three JSON Schemas, `ConsumerContractIT` | `4c6b5c8` | `ci` 43671142174 success |
| 2026-11-15 | reconcile-ai | Q2.1 `GatewayChatPort`, HTTP adapter, service token, idempotency key, one same-key retry | `979fbaf` | `ci` 43713009631 success |
| 2026-11-15 | reconcile-ai | Q2.2 each gateway code mapped to a job failure reason | `887ec9f` | `ci` 43714292363 success |
| 2026-11-16 | reconcile-ai | Q2.3 re-run blocked after an unknown outcome until a second person reconciles (migration V12) | `7c0f9c3` | `ci` 43785259349 success |

Questions you should expect, with the evidence:

| Question | Short answer | Evidence |
|---|---|---|
| Why an idempotency key, and what is in it? | One logical call must not be billed twice. Key is `recon:<jobId>:<step>:<attempt>`; the gateway accepts 8 to 128 characters of `[A-Za-z0-9._:-]`. The step is the workflow step (`investigate`), so a job re-claimed by another instance sends the same key. | section 6 cases 1 to 3; section 7 request; `IdempotencyKeysTest` |
| What happens on a timeout after the request was sent? | The gateway answers 504 `UNKNOWN_OUTCOME` and records it. The caller does not retry. A same-key resend gets 409 `IDEMPOTENCY_UNKNOWN_OUTCOME` naming the earlier ledger row. | section 6 cases 4 and 5; section 7 case B |
| When does the caller retry? | Once, same key and same body, only when the gateway says nothing was sent (for example 503 `NOT_SENT`, `Retry-After: 5`) and the wait still fits the job deadline. | section 7 case A; `HttpGatewayChatAdapterTest` |
| Where does the tenant come from? | The token only. A tenant header is 400 `TENANT_OVERRIDE_REJECTED`; a `tenantId` body field is 400 `INVALID_REQUEST`. | section 6 cases 10 and 11 |
| Why require `exp`? | Without it a stolen token never expires. The gateway accepted such tokens until 2026-11-15. | section 6 case 9; `ServiceTokenIT.missingExpiryIsRejected` |
| How do you know caller and gateway agree on the format? | Both repositories read the same three JSON Schemas. The gateway test validates its real responses against them; the reconcile-ai test validates its real request body against the request schema. | `ConsumerContractIT` (6); `HttpGatewayChatAdapterTest` |
| Why can an analyst not just re-run a failed job? | After an unknown outcome the provider may already have billed it. A new job gets a new key, so the gateway could not recognise it as the same call. A second person (not the starter) must check the gateway ledger and record the invocation id or ticket id. | section 9 |
| What would you do about it at scale? | The ledger check is manual today; automating it means calling the gateway's invocation lookup. That is not built. | section 10 |

## 6. Gateway side: real requests and responses (captured 2026-11-16)

How captured: a throwaway test (deleted afterwards, not in the repository) started the real gateway with Testcontainers
Postgres and Redis, the stub provider, and a local key-set endpoint. It signed realm-style service tokens and called
`POST /api/v1/chat` over HTTP. Bodies below are the real responses; ids and timestamps are from that run. Tenant ids
are synthetic. Whether a real identity realm emits the same token claims is UNVERIFIED.

Token used (payload only): `tenant_id` `tenant-demo-0559cc59`, `sub` `6f1c2b0e-5d1a-4c55-9d3e-2f0a7a9b1c11`, `aud`
`ai-gateway`, `azp` `reconcile-ai`, `roles` `["GATEWAY_CONSUMER"]`, `iss` `https://sso.test.example/realms/platform`,
`exp` and `iat` 300 s apart.

Request used for cases 1 and 2 (headers: `Authorization: Bearer <token>`, `Idempotency-Key`, `Content-Type: application/json`):

```json
{"taskClass":"SUMMARY","messages":[{"role":"USER","content":"Summarise break B-1 in one line."}],
 "settings":{"temperature":0.0,"maxOutputTokens":32}}
```

| # | Idempotency-Key and body | HTTP | Retry-After | Response body | Ledger row |
|---|---|---|---|---|---|
| 1 | `recon:0f4b1c2e-6a7d-4f2a-9b3c-1d2e3f4a5b6c:investigate:1`, body above | 200 | none | `{"invocationId":"5cc825c0-1426-4e85-8e49-41919a0a0728","correlationId":"0e974649-1b11-4833-bafd-c3d31a5cb037","status":"OK","output":"Stub response for a summary request with 1 message(s).","usage":{"inputTokens":6,"outputTokens":9,"source":"PROVIDER_REPORTED"}}` plus header `X-Correlation-Id` equal to `correlationId` | `OK` |
| 2 | same key, same body | 200 | none | `{"invocationId":"af2bbaa0-69b7-46be-a8fe-a99a3c5ca9a0","status":"IDEMPOTENT_REPLAY","usage":{"inputTokens":6,"outputTokens":9,"source":"PROVIDER_REPORTED"},"replayOf":"5cc825c0-1426-4e85-8e49-41919a0a0728"}` | `IDEMPOTENT_REPLAY` (new row) |
| 3 | same key, different message `"A different question."` | 422 | none | `{"code":"IDEMPOTENCY_KEY_REUSED","message":"This Idempotency-Key was already used with a different request body.","correlationId":"6dcc6fd8-…"}` | none added |
| 4 | key `recon:11111111-2222-4333-8444-555555555555:investigate:1`, content `[[stub:fail=UNKNOWN]] summarise` | 504 | none | `{"code":"UNKNOWN_OUTCOME","message":"The provider did not answer in time after the request was sent. It may have processed it, so the gateway will not retry. Check this invocation before resubmitting.","invocationId":"6ddc17bf-5ef2-4204-b9a8-c22a4167af20",…}` | `UNKNOWN_OUTCOME` |
| 5 | same key as 4 | 409 | none | `{"code":"IDEMPOTENCY_UNKNOWN_OUTCOME","message":"The earlier request with this Idempotency-Key ended with an unknown outcome: the provider may have processed it. It will not be retried automatically.","invocationId":"6ddc17bf-5ef2-4204-b9a8-c22a4167af20",…}` (same `invocationId` as case 4) | none added |
| 6 | content `[[stub:fail=NOT_SENT]] summarise` | 503 | `5` | `{"code":"NOT_SENT","message":"The model provider could not be reached. Nothing was processed; it is safe to retry with the same Idempotency-Key.","invocationId":"3c40a38e-c0f7-4d9a-8f85-88a5d7c3534b",…}` | `NOT_SENT` |
| 7 | injection phrasing plus a card number | 422 | none | `{"code":"RISK_BLOCKED","message":"This request was blocked by the tenant's risk policy. Nothing was sent to a model.","invocationId":"1dc73dd9-e733-494c-bdef-f46cadd84b41",…}` | `RISK_BLOCKED` |
| 8 | tenant budget set to 60 tokens (`PUT /api/v1/admin/budgets/<tenant>` returned 200), then calls of `maxOutputTokens` 10 until blocked | 429 | `80438` (seconds to the window reset) | `{"code":"BUDGET_BLOCKED","message":"This tenant's budget for the current window is used up. It resets at 2026-11-17T00:00:00Z.","invocationId":"68e5d8cc-8ead-4dca-bf1d-6511340df5d5",…}` | `BUDGET_BLOCKED` |
| 9 | token with no `exp` claim (all else valid), body as case 1 | 401 | none | `{"code":"UNAUTHENTICATED","message":"A valid bearer token is required.","timestamp":"…"}` | none (0 rows for that tenant) |
| 10 | body gains `"tenantId":"tenant-someone-else"` | 400 | none | `{"code":"INVALID_REQUEST","message":"Request body is not valid JSON for this endpoint, or contains a field this endpoint does not accept.",…}` | none |
| 11 | header `X-Tenant-Id: tenant-someone-else`, valid body | 400 | none | `{"code":"TENANT_OVERRIDE_REJECTED","message":"Tenant is taken from the access token only. Remove the tenant header or parameter.",…}` | none |

Ledger rows the demo tenant ended with (from `invocation_ledger`, cases 1 to 7):

| status | idempotency_key | tenant_id | subject |
|---|---|---|---|
| OK | `recon:0f4b1c2e-6a7d-4f2a-9b3c-1d2e3f4a5b6c:investigate:1` | `tenant-demo-0559cc59` | `6f1c2b0e-5d1a-4c55-9d3e-2f0a7a9b1c11` |
| IDEMPOTENT_REPLAY | same key | same | same |
| UNKNOWN_OUTCOME | `recon:11111111-2222-4333-8444-555555555555:investigate:1` | same | same |
| NOT_SENT | `recon:22222222-3333-4444-8555-666666666666:investigate:1` | same | same |
| RISK_BLOCKED | `recon:33333333-4444-4555-8666-777777777777:investigate:1` | same | same |

What to say: the ledger `tenant_id` and `subject` come from the token, not from anything the caller typed; a refused
request (cases 9 to 11) writes no row, a policy refusal (cases 7 and 8) writes exactly one; the 504 and the following
409 name the same ledger row.

## 7. reconcile-ai side, Q2.1: the adapter (captured 2026-11-16)

Code: `infrastructure/gateway/HttpGatewayChatAdapter.java`, `ClientCredentialsTokenSource.java`, `GatewayConfig.java`
in the reconcile-ai repository. Off by default (`GATEWAY_ENABLED=false`); with it on, the investigation's model call
goes through the gateway instead of the direct client. Tests: `HttpGatewayChatAdapterTest` (7),
`IdempotencyKeysTest` (4), `GatewayConfigTest` (3).

How captured: a throwaway test pointed the real adapter at a local fake gateway and fake token endpoint (JDK
`HttpServer`). The fake replays the real gateway's 503 and 504 bodies from section 6. The 200 body has the real
shape with different output text. No real gateway or provider was called; running reconcile-ai against a live
gateway is not done (section 10).

**Case A. 503 `NOT_SENT` then 200.** What the gateway received, attempt 1 and attempt 2 (identical):

```http
POST /api/v1/chat
Authorization: Bearer <service token>
Idempotency-Key: recon:0f4b1c2e-6a7d-4f2a-9b3c-1d2e3f4a5b6c:investigate:1
Content-Type: application/json

{"taskClass":"REASONING",
 "messages":[{"role":"SYSTEM","content":"You are a reconciliation analyst."},
             {"role":"USER","content":"Break B-1: ledger 10.00 vs external 9.00. Propose a root cause."}],
 "settings":{"maxOutputTokens":700,"temperature":0.0}}
```

| Check | Result |
|---|---|
| Same key on both attempts | true |
| Same body on both attempts | true |
| Wait before the retry | 5 s (the gateway's `Retry-After: 5`) |
| Service-token requests for the one call | 1 (token cached until 30 s before `expires_in`) |
| Token request form | `grant_type=client_credentials&client_id=reconcile-ai&client_secret=<redacted>` |
| Reply to the application | status `OK`, invocationId `5cc825c0-1426-4e85-8e49-41919a0a0728`, tokens in/out 61/9 |

**Case B. 504 `UNKNOWN_OUTCOME`.** Requests the gateway received: 1. Waits: none. The adapter throws
`GatewayCallException` with http 504, code `UNKNOWN_OUTCOME`, invocationId `6ddc17bf-5ef2-4204-b9a8-c22a4167af20`;
the job reason is `GATEWAY_UNKNOWN_OUTCOME` with the outcome flagged unknown. A second scripted 200 reply was never
used, which is the proof that nothing was resent.

Other adapter cases in `HttpGatewayChatAdapterTest` (all pass): request body validates against
`chat-request.v1.json`; no retry on 409 `IDEMPOTENCY_UNKNOWN_OUTCOME` or 429 `BUDGET_BLOCKED`; no retry when
`Retry-After` plus one request timeout would pass the job deadline; connection refused is `TRANSPORT_NOT_SENT` and
is retried once.

## 8. reconcile-ai side, Q2.2: every gateway code mapped to a job failure reason (captured 2026-11-16)

Code: `application/gateway/GatewayFailure.java`; the job runner calls it when a gateway call fails. Test:
`GatewayFailureTest` (3 cases, covers all 26 codes below). The reason is `GATEWAY_<code>` (short, no free text);
a code that is not recognisable becomes `GATEWAY_ERROR`. The audit entry also carries the gateway `invocationId`.

| Gateway code | Job failure reason | Outcome unknown (blocks re-run) |
|---|---|---|
| `UNKNOWN_OUTCOME` | `GATEWAY_UNKNOWN_OUTCOME` | true |
| `IDEMPOTENCY_UNKNOWN_OUTCOME` | `GATEWAY_IDEMPOTENCY_UNKNOWN_OUTCOME` | true |
| `TRANSPORT_UNKNOWN_OUTCOME` (sent, no answer) | `GATEWAY_TRANSPORT_UNKNOWN_OUTCOME` | true |
| `IDEMPOTENCY_IN_PROGRESS` | `GATEWAY_IDEMPOTENCY_IN_PROGRESS` | true (see section 10, this disagrees with the platform TDD) |
| `BUDGET_BLOCKED`, `RISK_BLOCKED`, `SENSITIVITY_BLOCKED`, `RATE_LIMITED`, `TENANT_CONCURRENCY_LIMIT` | `GATEWAY_<code>` | false |
| `NOT_SENT`, `RETRYABLE_FAILURE`, `OVERLOADED`, `MODEL_UNAVAILABLE`, `GOVERNANCE_UNAVAILABLE`, `NO_ELIGIBLE_MODEL`, `TRANSPORT_NOT_SENT` | `GATEWAY_<code>` | false |
| `INVALID_REQUEST`, `MISSING_HEADER`, `TENANT_OVERRIDE_REJECTED`, `UNAUTHENTICATED`, `FORBIDDEN`, `PROMPT_NOT_FOUND`, `REQUEST_TOO_LARGE`, `IDEMPOTENCY_KEY_REUSED`, `PROMPT_INTEGRITY_FAILURE`, `PROVIDER_CONTRACT_FAILURE` | `GATEWAY_<code>` | false |

## 9. reconcile-ai side, Q2.3: re-run blocked after an unknown outcome (captured 2026-11-16)

Code: migration `V12__gateway_outcome_unknown.sql` (columns `outcome_unknown`, `reconciled_at`, `reconciled_by`,
`reconcile_ref`), the check in `InvestigationService.start`, and `POST /api/v1/investigations/{jobId}/reconcile`
(roles `APPROVER_L2` or `SRE_ADMIN`). Test: `GatewayOutcomeGuardIT` (5 cases, real Postgres).

How captured: a throwaway test called the real running application over HTTP. The failed job was seeded with SQL
(a FAILED job with reason `GATEWAY_UNKNOWN_OUTCOME`, flag set, started by `m1`) because a real unknown outcome needs a
live gateway; the guard, the endpoint, the roles and the audit entry are all real. Tenant `TENANT_CAPTURE`.

| # | Who | Request | HTTP | Response body |
|---|---|---|---|---|
| 1 | analyst `m1` | `POST /api/v1/breaks/{breakId}/investigations` `{}` | 409 | `{"code":"OUTCOME_UNRECONCILED","message":"An earlier gateway call for this break may have run; reconcile it before re-investigating"}` |
| 2 | analyst `m1` | `POST /api/v1/investigations/{jobId}/reconcile` `{"reference":"TICKET-1042"}` | 403 | empty (the analyst role cannot reconcile) |
| 3 | `m1` with `SRE_ADMIN` | same | 409 | `{"code":"RECONCILER_MUST_DIFFER","message":"The person who started the job cannot reconcile it"}` |
| 4 | `m2`, `SRE_ADMIN` | `{"reference":"looked at it, seems fine"}` | 400 | `{"code":"INPUT_REJECTED","message":"reference must be 3 to 64 characters of letters, digits and . _ : -"}` |
| 5 | `m2`, `SRE_ADMIN` | `{"reference":"6ddc17bf-5ef2-4204-b9a8-c22a4167af20"}` | 200 | job JSON: `status` `FAILED`, `failureReason` `GATEWAY_UNKNOWN_OUTCOME` |
| 6 | analyst `m1` | start again | 409 | `{"code":"EVIDENCE_NOT_READY",…}` (the guard no longer blocks; this break has no evidence, so the ordinary check answers) |
| 7 | `m2` | reconcile the same job again | 409 | `{"code":"NOT_AWAITING_RECONCILIATION","message":"This job has no unreconciled gateway outcome"}` |

Job row after step 5: `outcome_unknown=true`, `reconciled_by=m2`, `reconcile_ref=6ddc17bf-5ef2-4204-b9a8-c22a4167af20`,
`reconciled_at` set. Audit row written: `INVESTIGATION_OUTCOME_RECONCILED` with details
`{"jobId":"5a699d80-…","reference":"6ddc17bf-5ef2-4204-b9a8-c22a4167af20"}`.

What to say: the reference is the same `invocationId` the gateway returned in section 6 case 4, which is how a person
ties the failed job to the gateway ledger row. The reference is an identifier, never free text (step 4). The
two-person rule mirrors the gateway's own two-person DLQ replay.

Other cases in `GatewayOutcomeGuardIT`: a failure where nothing was sent (`GATEWAY_BUDGET_BLOCKED`) does not block a
re-run; another tenant's job is 404; recovery of a job whose node died is not flagged when the gateway route is off (the flagged case on the gateway route has no test yet).

**Test results (real runs, 2026-11-15 and 2026-11-16, stub provider)**

| Suite | Result | Where |
|---|---|---|
| `ServiceTokenIT` | 7 run, 0 failures | ai-gateway, CI run 43708910928 |
| `ConsumerContractIT` | 6 run, 0 failures | ai-gateway, CI run 43671142174 |
| ai-gateway full local suite | 814 run, 0 failures, 4 skipped (2026-11-15) | local `./mvnw -B verify` |
| `IdempotencyKeysTest` + `HttpGatewayChatAdapterTest` + `GatewayConfigTest` + `GatewayFailureTest` | 4 + 7 + 3 + 3 = 17 run, 0 failures | reconcile-ai local surefire |
| reconcile-ai full surefire suite | 115 run, 0 failures, 23 classes | local `mvn test` |
| `GatewayOutcomeGuardIT` | 5 run, 0 failures | reconcile-ai local failsafe |
| `InvestigationFlowIT`, `InvestigationRecoveryIT` (regression check after the changes) | 10 and 1 run, 0 failures | reconcile-ai local failsafe |
| reconcile-ai full CI (`mvn clean verify` plus infra and UI jobs) | success on `979fbaf`, `887ec9f`, `7c0f9c3` | runs 43713009631, 43714292363, 43785259349 |

Run commands for the reconcile-ai side:

```bash
cd D:/Dev/reconcile-ai
mvn -q test -Dtest='com.reconcileai.gateway.*Test'
mvn -q verify -Dtest=skip -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=GatewayOutcomeGuardIT -Dfailsafe.failIfNoSpecifiedTests=false
```

## 10. Not done yet, and known differences from the platform design (say these before you are asked)

| Item | State |
|---|---|
| reconcile-ai calling a running ai-gateway end to end | not run. The adapter is tested against a fake gateway; the gateway is tested over HTTP separately. The two have not met. |
| `GatewayUnknownOutcomeIT` named in the platform plan (controlled 504 causes one provider request, job ends) | not built. Section 7 case B is the unit-level equivalent. |
| `IDEMPOTENCY_IN_PROGRESS` | the code flags it as an unknown outcome and does not recheck. The platform TDD says one same-key recheck and does not call it unknown. Code and TDD disagree; open. |
| Retry policy for `GOVERNANCE_UNAVAILABLE`, `PROVIDER_CONTRACT_FAILURE`, `RATE_LIMITED` | the TDD says no retry for the first two and one retry for the third; the adapter does the opposite. Open. |
| Gateway `invocationId` stored per job | kept in the audit entry on a failed call only, not on success. |
| Ledger check after an unknown outcome | manual. Nothing calls the gateway's invocation lookup. |
| Token claims from a real identity realm | UNVERIFIED; tests sign tokens with a local key. |

## 11. Other changes in this work

- `OutboxTransactionalIT` no longer asserts `published_at IS NULL` (commit `4d7966d`): the relay context cached by
  `KafkaRelayIT` can publish the row in the same JVM. Caused one flaky CI failure (run 43444853256, passed on re-run).
- `docs/integration/CAPABILITY_INVENTORY.md`: 17 Q2 capabilities with source, test class and pass counts; last
  full local run 795 run, 4 skipped, 0 failures at `8f5b627`; last green CI run 43708910928 on `4a22b19` (2026-11-15, includes all five increments and the `exp`-required validator).
- Full local `./mvnw -B verify` on 2026-11-15 with increments 3, 4 and 5 in the tree (on top of `89db71d`): 814 run,
  0 failures, 0 errors, 4 skipped, 5 min 11 s.

---

## 12. Q2.3 to Q2.6 completion (2026-11-16, local runs)

| Item | Test | Result |
|---|---|---|
| Retry rules match TDD §5.3 | `HttpGatewayChatAdapterTest` (10) | pass |
| 504 then 409: one request, same key, no retry, job flagged, re-run refused | `GatewayUnknownOutcomeIT` (3) | pass |
| Job, key and invocation id correlate; one spend row | `GatewayLedgerCorrelationIT` (1) | pass |
| Masked card and IBAN reach gateway as tokens; SENSITIVITY and RISK go to manual review; BUDGET fails with no proposal | `GatewayPolicyRoutingIT` (4) | pass |
| Gateway lookup shows `dataSensitivity`, `firstTokenMs` | `InvocationViewFieldsIT` (2) | pass |

reconcile-ai full run: 119 unit and 140 integration tests, 0 failures. Gateway side uses a scripted stand-in for HTTP;
the refusals are proven on the real gateway by its own ITs. Q2.7 live run: not run, no key available (UNVERIFIED).

## 13. Security review of the consumer path

Four changes, each covered by `ConsumerPathHardeningIT` (10 cases), `RiskPolicyTest` (split-card cases) and `PatternDetectorTest`:

1. Detection: dotted cards (`4111.1111.1111.1111`); fullwidth digits and zero-width or other format characters (text is NFKC-normalized and `Cf` characters removed when the plain pass finds nothing); an identifier split across two messages (messages joined with one space and detected again; each fragment masked with its type token; counted once).
2. Stop sequences in request settings that contain a structured identifier are refused with 400 `INVALID_REQUEST`; the value is not echoed, because settings are not masked.
3. JWT identity claims are validated: `tenant_id` a string of 1 to 64, `sub` a string of 1 to 128, `roles` absent or a list of strings. Otherwise 401 (a numeric `tenant_id` used to give 500).
4. The idempotency fingerprint is bound to the token subject. The same key and body from another subject in the same tenant gets 422 `IDEMPOTENCY_KEY_REUSED` with no pointer to the other call; the owner still replays. Keys stay unique per tenant.

Remaining limits: a card written in words, other obfuscation, and no detection in names or addresses. Responses are not masked.

## 14. Consumer section: tool calling through `/chat` (D1.3.1, ADR-24)

Contract, shared with ops-agent: `platform/contracts/gateway/tool-calling.v1.md`. The gateway forwards the tools you
offer and returns the model's tool calls. **It never runs a tool.** You run your own tools (read-only, RBAC-checked,
audited on your side) and send the results back as `TOOL` turns in the next step.

What a consumer sends, per step:

- `POST /api/v1/chat`, `Authorization: Bearer <client-credentials JWT>` (audience `ai-gateway`, `tenant_id`, role
  `GATEWAY_CONSUMER`; its `azp` or `client_id` is the client id the allow-list is keyed by), `Idempotency-Key:
  <runId>:<step>`, `X-Agent-Run-Id: <runId>` (`[A-Za-z0-9._:-]{8,128}`).
- Body: `taskClass: AGENT_TOOL_STEP`, `messages` (the whole conversation so far: SYSTEM, USER, then for each earlier
  step the ASSISTANT turn with `toolCalls` exactly as returned and one `TOOL` turn per call with its `toolCallId`),
  `tools` (1–16, same list every step), optional `settings`.
- The tool names must be on your client's allow-list (`gateway.tools.clients`). For ops-agent:
  `ops-agent-gateway: [queryPrometheus, searchLogs, readRunbook, checkHealth]` (its `@Tool` method names).

What comes back: `finishReason` always; when it is `TOOL_CALLS`, `toolCalls [{id, name, arguments}]` (arguments is JSON
text from the model: untrusted, validate before use), and `output` may be empty. `STOP` with `output` ends the loop.

| You get | Meaning | What to do |
|---|---|---|
| 400 `INVALID_TOOLS` | a contract rule (names, sizes, schema, task class, `prompt` with tools, dangling `toolCallId`, missing `X-Agent-Run-Id`, tools on `/chat/stream`) | fix the request; no row, no key claimed |
| 403 `TOOL_NOT_ALLOWED` | a tool name off your client's allow-list (`details.tools`), or no client id in the token | ask the operator to list it; no row |
| 422 `RISK_BLOCKED` | a tool result (or other turn) scored over the tenant's block threshold | treat the tool output as hostile; one row, key released |
| 422 `TOOLS_NOT_SUPPORTED` | no routable model declares tool calling | operator catalogue/routing fix; one row, key released |
| 429 `AGENT_RUN_LIMIT` | the run used 12 steps or 40 000 tokens (`details.limit` STEPS/TOKENS) | stop the run, escalate to a person; no row |
| 502 `PROVIDER_CONTRACT_FAILURE` | the model asked for a tool you did not offer, or a malformed tool answer | count it as a failed step |

Guarantees the consumer can rely on: TOOL content is screened and masked like USER content (a card number in a log
line is masked before the model sees it and makes the call `RESTRICTED`); agent steps never hit a cache; the ledger
holds the run id, tool names offered and called and the call count, never arguments or results; metrics carry no tool
name or run id. Not in v1: streaming, `tool_choice`, and an idempotent replay never returns the tool calls (it returns
`finishReason` only), so after a lost response re-run the step under a new key.

Evidence (stub provider, local, Testcontainers): `ToolCallingIT` (7: round trip with three ledger rows, cache bypass,
403, eight 400 cases plus stream, injection in a tool result blocked, card in a tool result masked and routed
`RESTRICTED`, 13th step 429), `ToolStepServiceTest` (6), `ConsumerContractIT.toolCallingShapes`,
`PayloadLeakageIT.toolPayloadsDoNotLeak`, `OpenAiToolMappingTest` (4), `BedrockToolMappingTest` (5),
`AgentRunStoreIT` (3). Bedrock and OpenAI tool calling were never run against the live services.

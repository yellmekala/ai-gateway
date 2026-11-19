# PLATFORM_FACTS

Facts read from code on 2026-11-13 at `8bf83df` (plus 4 uncommitted files under `gateway-eval` and `docs/evidence/phase14`).
Path prefixes: `api/` = `gateway-api/src/main/java/com/explore/aigateway/api/`, `core/` = `gateway-core/src/main/java/com/explore/aigateway/core/`,
`mig/` = `gateway-adapters/src/main/resources/db/migration/`, `yml` = `gateway-api/src/main/resources/application.yml`.
UNVERIFIED = not confirmed in code.

## 1. Endpoints

Roles are JWT `roles` values; Spring adds `ROLE_`. Source: `api/security/SecurityConfig.java`. Unlisted paths: `denyAll`.

| Method | Path | Roles | Source |
|---|---|---|---|
| POST | `/api/v1/chat` | GATEWAY_CONSUMER | `api/chat/ChatController.java` |
| POST | `/api/v1/chat/stream` | GATEWAY_CONSUMER | `api/chat/StreamController.java` |
| GET | `/api/v1/invocations/{invocationId}` | GATEWAY_CONSUMER, GATEWAY_OPERATOR | `api/ledger/InvocationQueryController.java` |
| GET | `/api/v1/invocations?from&to&status&limit=50&cursor` | same | same |
| GET | `/api/v1/usage/rollups?from&to&granularity=HOUR` | same | `api/usage/UsageController.java` |
| GET | `/api/v1/feed` (SSE: `hello`, `call`) | same | `api/feed/FeedController.java` |
| GET/PUT | `/api/v1/admin/budgets/{tenantId}` | GATEWAY_OPERATOR | `api/admin/OperatorController.java` |
| DELETE | `/api/v1/admin/cache/{tenantId}` | GATEWAY_OPERATOR | same |
| GET | `/api/v1/admin/outbox/backlog`, `/poison?limit` (1–500) | GATEWAY_OPERATOR | `api/admin/OutboxAdminController.java` |
| POST | `/api/v1/admin/outbox/{eventId}/requeue` | GATEWAY_OPERATOR | same |
| POST/GET/DELETE | `/api/v1/admin/ledger-exports/{tenantId}` | GATEWAY_OPERATOR | `api/export/LedgerExportController.java` |
| POST | `/api/v1/prompts` (201 + Location) | PROMPT_OWNER, PROMPT_ADMIN | `api/prompt/PromptController.java` |
| GET | `/api/v1/prompts`, `/{promptId}/versions`, `/{promptId}/versions/{v}`, `/{promptId}/diff?from&to` | same | same |
| POST | `/api/v1/prompts/{promptId}/versions/{v}/promote` | same | same |
| PUT | `/api/v1/prompts/{promptId}/eval-datasets/{datasetVersion}` (201) | same | `api/eval/EvalController.java` |
| GET | `/api/v1/prompts/{promptId}/eval-datasets`, `/eval-datasets/{dv}`, `/versions/{v}/eval-runs`, `/eval-runs/{runId}/judge` | same | same |
| POST | `/api/v1/prompts/{promptId}/versions/{v}/evaluate` | same | same |
| GET | `/api/v1/audit/ledger?from&to&status&limit&cursor`, `/api/v1/audit/ledger/{invocationId}` | SECURITY_AUDITOR only | `api/audit/AuditController.java` (D1.2.3) |
| GET | `/api/v1/audit/events?from&to&limit=100`, `/api/v1/audit/policy-decisions?from&to&limit=100` (window ≤ 31 days, limit 1–500) | SECURITY_AUDITOR only | same; `core/audit/AuditQuery.java` |
| GET | `/api/v1/review-queue?status&limit=50` (1–200), `/api/v1/review-queue/{id}` | RISK_REVIEWER, SECURITY_AUDITOR | `api/review/ReviewController.java` (D1.2.4) |
| POST | `/api/v1/review-queue/{id}/decision` `{decision: APPROVED\|REJECTED, label}` | RISK_REVIEWER; the caller who made the call cannot decide (403 `REVIEW_SELF_APPROVAL`); 409 `REVIEW_ALREADY_DECIDED`; 422 `REVIEW_LABEL_MISMATCH` | same; `core/review/ReviewPolicy.java` |
| GET | `/actuator/health/**` | public | `SecurityConfig.java` |
| GET | `/actuator/prometheus` | public, management port only; denied on the API port | same |
| (aggregator) GET | `/api/v1/usage/rollups` | GATEWAY_CONSUMER, GATEWAY_OPERATOR; tenant from the token only | `usage-aggregator/.../aggregator/config/SecurityConfig.java`, `api/UsageController.java` |
| (aggregator) GET | `/api/v1/admin/dlq`, `/api/v1/admin/dlq/{id}` | PLATFORM_OPERATOR, PLATFORM_ADMIN | same, `api/DeadLetterController.java` |
| (aggregator) POST | `/api/v1/admin/dlq/{id}/request-replay`, `/request-discard` | PLATFORM_OPERATOR | same |
| (aggregator) POST | `/api/v1/admin/dlq/{id}/approve`, `/reject` | PLATFORM_ADMIN; the requester cannot approve (403 `DLQ_SELF_APPROVAL`, by token subject) | same |

Aggregator security: VERIFIED 2026-11-18 from `SecurityConfig.java` (RS256 only, issuer, audience, expiry, `tenant_id` required; any other path `denyAll`; `/actuator/prometheus` on the management port only) and tests `RollupIT.theRollupEndpointIsAuthenticatedAndRoleChecked` (401 no/forged token, 403 wrong role, tenant parameter ignored), `DlqIT.replayNeedsADifferentPersonToApprove` and `DlqIT.anActionOnTheWrongStateOrAnUnknownEntryIsRefusedWithAStableCode` (401/403/409/404), `AggregatorPrometheusIT`.

Prompt-role constants: `core/prompt/PromptAuthoringPolicy.java` (`PROMPT_OWNER`, `PROMPT_ADMIN`).

Auditor and reviewer (D1.2.3, D1.2.4, VERIFIED 2026-11-18 by `AuditorAccessIT`, `ReviewQueueIT`, `ConsoleOidcLoginIT`):
- `SECURITY_AUDITOR` (`SecurityConfig.ROLE_AUDITOR`) has GET on `/api/v1/audit/**` and the review queue, and nothing else: chat, admin, export, prompts and review decisions are 403. Any non-GET on `/api/v1/audit/**` is 403 (`denyAll`). No auditor-only read is open to another role.
- Tenant from the token only, inside every query; another tenant's id is 404; a tenant header is 400 as elsewhere.
- What the reads return: ledger metadata (same fields as `GET /invocations`), `audit_event` rows (actor, action, target, `details` of ids and codes), `security_audit` rows (detector type, count, score, action, subject, correlation id). No prompt, response or matched text exists in those tables.
- `RISK_REVIEWER` (`core/review/ReviewPolicy.ROLE_REVIEWER`) reads and decides review items. A decision writes audit action `REVIEW_DECIDED`.

### 1a. POST /api/v1/chat — request (`api/chat/ChatRequest.java`)

Header `Idempotency-Key`: required, 8–128 chars, `[A-Za-z0-9._:-]+` (`ChatController.java`). A missing key returns 400 `MISSING_HEADER`, an invalid one 400 `INVALID_REQUEST`.
Header `X-Agent-Run-Id` (D1.3.1): optional, `[A-Za-z0-9._:-]{8,128}`; required with `tools` (400 `INVALID_TOOLS`); a bad value is 400 `INVALID_REQUEST`. See §11.

| Field | Type | Required | Limits |
|---|---|---|---|
| `taskClass` | enum `SUMMARY, EXTRACTION, REASONING, CLASSIFICATION, EMBEDDING, AGENT_TOOL_STEP` (`core/invocation/TaskClass.java`) | yes | `AGENT_TOOL_STEP` requires `tools` (§11) |
| `messages[]` | list | exactly one of `messages` / `prompt` | 1–50 items |
| `messages[].role` | enum `SYSTEM, USER, ASSISTANT, TOOL` (`core/invocation/MessageRole.java`) | yes | `TOOL` only with `AGENT_TOOL_STEP` |
| `messages[].content` | string | yes, not blank; may be null on an `ASSISTANT` turn with `toolCalls`; required (may be empty) on `TOOL` | ≤ 32,000 |
| `messages[].toolCalls[]` | `{id, name, arguments}` | `ASSISTANT` only | 1–16; id ≤ 64; name `[A-Za-z0-9_-]{1,64}`; arguments JSON text ≤ 16 KB |
| `messages[].toolCallId` | string | `TOOL` only, required there | ≤ 64; must answer an earlier `toolCalls[].id` |
| `tools[]` | `{name, description?, parameters}` | with `AGENT_TOOL_STEP` only | 1–16; unique names `[A-Za-z0-9_-]{1,64}`; description ≤ 1024; `parameters` a JSON Schema object with `"type":"object"`, ≤ 8 KB |
| `settings.temperature` | decimal | no | 0.0–2.0 |
| `settings.topP` | decimal | no | 0.0–1.0 |
| `settings.maxOutputTokens` | int | no | 1–32,000 |
| `settings.stopSequences` | string[] | no | ≤ 4 items, each ≤ 64 |
| `settings.seed` | long | no | — |
| `prompt.promptId` | string | if `prompt` | ≤ 128 |
| `prompt.variables` | map string→string | no | ≤ 32 keys, key ≤ 64, value ≤ 32,000 |

- `settings` together with `prompt` → 400 (`isSettingsOnlyWithMessages`).
- Unknown JSON fields → 400 `INVALID_REQUEST` (`yml` `fail-on-unknown-properties: true`; `api/error/GatewayExceptionHandler.java`).
- Body over 262,144 bytes → 413 `REQUEST_TOO_LARGE`, checked before parsing (`api/security/RequestSizeLimitFilter.java`, `yml` `gateway.limits.max-request-bytes`).
- A header or query parameter named `x-tenant-id`, `x-tenant`, `tenant-id`, `tenant_id`, `tenantid` or `tenant` (any case) → 400 `TENANT_OVERRIDE_REJECTED`, even with a valid token (`api/security/TenantOverrideRejectionFilter.java`).

### 1b. POST /api/v1/chat — 200 response (`api/chat/ChatResponse.java`)

Header `X-Correlation-Id`. Body (null fields omitted): `invocationId` (UUID), `correlationId` (UUID), `status` (InvocationStatus),
`output` (string), `usage {inputTokens, outputTokens, source: PROVIDER_REPORTED|ESTIMATED}`, `replayOf` (UUID), `cache` (string tier), `risk` (string action), `dataSensitivity` (`PUBLIC|INTERNAL|RESTRICTED`, the level on the call's ledger row; absent for `IDEMPOTENT_REPLAY`, whose row is not classified), `firstTokenMs` (the row's `first_token_ms`; streams only, so never present on `POST /chat`). Both are additive and optional in `chat-response.v1.json` (same v1).
D1.3.1 (additive, same v1): `finishReason` (`STOP|LENGTH|CONTENT_FILTER|TOOL_CALLS|OTHER`, always present; `STOP` on a cache hit; the original's on a replay, `OTHER` when the original row predates the column) and `toolCalls [{id, name, arguments}]` (only when `finishReason` is `TOOL_CALLS`; never on a replay).
The response has no model key.

`InvocationStatus` (`core/invocation/InvocationStatus.java`): `OK, FALLBACK_OK, CACHE_HIT_EXACT, CACHE_HIT_SEMANTIC, IDEMPOTENT_REPLAY, BUDGET_BLOCKED, RISK_BLOCKED, SENSITIVITY_BLOCKED, NOT_SENT, RETRYABLE_FAILURE, PROVIDER_CONTRACT_FAILURE, UNKNOWN_OUTCOME, PARTIAL_STREAM, CACHE_DEGRADED, GOVERNANCE_UNAVAILABLE`.
On a 200, `status` is a success-type value. Blocked and failed outcomes come back as errors (1c), not in a 200 body (from `InvocationService.java`; I did not check every path).

### 1c. Error shape and codes

Content type `application/json`, **not problem+json** (`yml` `spring.mvc.problemdetails.enabled: false`; `api/error/ApiErrorWriter.java`).
Body `ApiError` (`api/error/ApiError.java`): `{code, message, correlationId?, invocationId?, timestamp, details?}`. Some errors set a `Retry-After` header (`GatewayExceptionHandler.java`).

Chat path codes (`api/invocation/InvocationService.java` unless noted):

| HTTP | code | Ledger row? | Notes |
|---|---|---|---|
| 400 | `INVALID_REQUEST`, `MISSING_HEADER`, `TENANT_OVERRIDE_REJECTED` | no | handler and filters |
| 400 | `INVALID_TOOLS` | no | D1.3.1 tool rules (`api/chat/ToolRequestValidator.java`); also any `tools` on `/chat/stream` |
| 403 | `TOOL_NOT_ALLOWED` (`details.tools`: the refused names) | no | D1.3.1: tool name off the client's allow-list, or no `azp`/`client_id` |
| 422 | `TOOLS_NOT_SUPPORTED` | yes, `PROVIDER_CONTRACT_FAILURE`, `NOT_EXECUTED`, no model | D1.3.1: no routable model declares `TOOL_CALLING` |
| 429 | `AGENT_RUN_LIMIT` (`details {limit: STEPS|TOKENS, steps, tokens}`, no Retry-After) | no (before the claim) | D1.3.1: per tenant + `X-Agent-Run-Id`; a retry of an already-claimed key still replays |
| 401 | `UNAUTHENTICATED` (+ `WWW-Authenticate: Bearer`) | no | `api/security/JsonSecurityErrorHandler.java`; the reason is never given |
| 403 | `FORBIDDEN` | no | wrong role |
| 404 | `PROMPT_NOT_FOUND` | no | no active prompt version |
| 409 | `IDEMPOTENCY_IN_PROGRESS` | no | same key still running |
| 409 | `IDEMPOTENCY_UNKNOWN_OUTCOME` | earlier row id in `invocationId` | earlier call's outcome unknown; not retried |
| 413 | `REQUEST_TOO_LARGE` | no | |
| 422 | `IDEMPOTENCY_KEY_REUSED` | no | same key, different body fingerprint |
| 422 | `RISK_BLOCKED` | yes | |
| 422 | `SENSITIVITY_BLOCKED` | yes | no reservation |
| 429 | `RATE_LIMITED` (Retry-After) | **no** (refused before the claim) | |
| 429 | `BUDGET_BLOCKED` (Retry-After = seconds to window reset) | yes | |
| 429 | `TENANT_CONCURRENCY_LIMIT` (Retry-After 1) | yes, status `NOT_SENT` | |
| 502 | `PROVIDER_CONTRACT_FAILURE` | yes | |
| 503 | `NO_ELIGIBLE_MODEL` | yes, `PROVIDER_CONTRACT_FAILURE` | |
| 503 | `GOVERNANCE_UNAVAILABLE` (Retry-After 5) | yes | budget control down; nothing sent |
| 503 | `OVERLOADED` (RA 1), `MODEL_UNAVAILABLE` (RA 5), `NOT_SENT`, `RETRYABLE_FAILURE` | yes | message: safe to retry with the same key |
| 503 | `STREAM_CAPACITY` (RA 1) | yes, status `NOT_SENT`, reservation released (`open.abandon()`) | stream only, `StreamController.java`; VERIFIED 2026-11-18: `StreamCapacityTest` (503, code, Retry-After 1, `abandon()` called) and `LedgerCompletenessTest.abandonedStreamIsNotSent` (NOT_SENT row, release). The stream executor is one virtual thread per task (`CoreWiring.streamExecutor`), so a refusal happens in practice only while the executor shuts down; load does not trigger it (the tenant cap `TENANT_CONCURRENCY_LIMIT` does). |
| 504 | `UNKNOWN_OUTCOME`, `PARTIAL_STREAM` | yes | never retried by the gateway |
| 500 | `PROMPT_INTEGRITY_FAILURE` | no | stored checksum mismatch |

**Idempotency and async:** there is no 202 status, no job state and no polling path in the chat code. A completed key replays as 200 with `status: IDEMPOTENT_REPLAY` and `replayOf`, and writes a new ledger row (`InvocationService.replay`). Claim TTL is 24h (`yml` `gateway.idempotency.claim-ttl`). To look up an outcome later, use `GET /api/v1/invocations/{id}`.

### 1d. POST /api/v1/chat/stream (`api/chat/StreamController.java`)

- Same request, header and pre-stream errors as `/chat`, in the JSON shape.
- On a replayed key the response is `application/json` `ChatResponse`, not SSE.
- Otherwise the response is `text/event-stream` with `Cache-Control: no-cache` and `X-Correlation-Id`. Events:
  - `routed` `{correlationId, model}`
  - `token` `{text}` (repeated)
  - a `:keep-alive` comment every 5s (`yml` `gateway.streaming.heartbeat`)
  - then one of `completed` `{invocationId, correlationId, status, usage?, dataSensitivity, firstTokenMs?}` or `error` `{code, message, invocationId, correlationId, status, usage?, dataSensitivity, firstTokenMs?}`. `firstTokenMs` equals the row's `first_token_ms` and is absent when the stream produced no token; `dataSensitivity` equals the row's `data_sensitivity` (`StreamController.java`, tested in `ResponseFieldsIT`).
- No final event is sent after a client disconnect. Maximum duration is 75s (`yml` `gateway.streaming.max-duration`).
- A started stream is never retried. The stream body exposes the model key in `routed`.

### 1e. Other request bodies

- `PUT /admin/budgets/{tenantId}` (`OperatorController.java`): `tokenLimit` Long ≥ 0, `costCeilingUsd` decimal ≥ 0 (at least one of the two), `windowSeconds` 60–2,678,400 (required), `enforcement` enum (required; `HARD_STOP` seen in `yml`; other values UNVERIFIED).
- `POST /prompts` (`api/prompt/RegisterPromptRequest.java`): `promptId` ≤ 128, `systemPrompt` ≤ 16,000, `userTemplate` ≤ 32,000 (required), `variables[]` ≤ 32, `settings` as in 1a.
- `POST .../promote` (`api/prompt/PromoteRequest.java`): `candidateChecksum` `[0-9a-f]{64}` (required), `expectedActiveVersion`, `evalRunId`.
- `POST .../evaluate` (`EvalController.java`): `datasetVersion` ≥ 1, `taskClass`, `repeats` 1–5, `judge` Boolean. If the judge is disabled → 422 `JUDGE_DISABLED`.
- `POST /admin/ledger-exports/{tenantId}`: `{from, to}` Instants. Too many rows → 422 `EXPORT_TOO_LARGE`; store down → 503 `EXPORT_STORE_UNAVAILABLE`.
- `GET /invocations/{id}` (`api/ledger/InvocationView.java`): `invocationId, correlationId, taskClass, status, modelKey, provider, inputTokens, outputTokens, usageSource, actualCostUsd, executionCertainty, gatewayLatencyMs, createdAt`. Also `firstTokenMs` and `dataSensitivity` (omitted when null).

## 2. Auth (`api/security/SecurityConfig.java`, `TenantContextFactory.java`, `yml`)

- Issuer: `GATEWAY_JWT_ISSUER`, default `https://issuer.local.example`. Audience: `GATEWAY_JWT_AUDIENCE`, default `ai-gateway`; one value, which must be in `aud`.
- Algorithm: RS256 only. Key source: exactly one of `GATEWAY_JWT_JWK_SET_URI` or `GATEWAY_JWT_PUBLIC_KEY_LOCATION` (X.509 PEM). Both or neither → startup fails.
- Validators: timestamps with 30s clock skew (`gateway.security.clock-skew`), issuer, audience, `tenant_id` present and not blank.
- Claims: tenant = `tenant_id`; user = `sub`; roles = `roles` (string list).
- Token lifetime: not set or capped by the gateway. `exp` is required (a token without it is 401) and enforced with 30s skew; the issuer chooses the value. VERIFIED 2026-11-18: `ServiceTokenIT.missingExpiryIsRejected`, `ChatEndpointIT.tokenValidation` (expired is 401), `ChatEndpointIT.tokenLifetimeIsTheIssuersChoice` (a 365-day token is accepted). The repo's dev tokens last 3600s (`scripts/dev-token.sh`) and the e2e tokens 1800s; there is no local issuer config.
- Service-to-service today: the same bearer JWT (same issuer and audience), with role `GATEWAY_CONSUMER` and a `tenant_id`. There is no mTLS or API key and no separate service audience in the code.
- **A new internal caller needs:** an RS256 token from the configured issuer with `aud` containing `ai-gateway`, a `tenant_id`, `roles: ["GATEWAY_CONSUMER"]`, a `sub`, and a valid `exp`. It must send `Authorization: Bearer`, `Content-Type: application/json` and `Idempotency-Key`, with no tenant header.
- CORS: only for `GATEWAY_CONSOLE_ORIGINS`; no credentials; allowed headers `Authorization, Content-Type, Idempotency-Key` (`SecurityConfig.corsSource`).

## 3. Tenant identifier

- Source: the JWT `tenant_id` claim only (`TenantContextFactory.java`). `core/tenant/TenantContext.java` requires it to be non-blank. `api/security/ClaimShapeValidator.java` also requires a string of 1 to 64 characters (no character pattern).
- Column: `tenant_id VARCHAR(64) NOT NULL` (`mig/V1__ledger_and_idempotency.sql`, `V2__...`, `V12__...`). A token tenant over 64 chars: VERIFIED 2026-11-19, rejected 401 `invalid_token` before any handler, value not echoed, no ledger row; never truncated or hashed (`ConsumerPathHardeningIT`, `ClaimShapeValidatorTest`: 64 accepted, 65 rejected).
- Path-parameter patterns (operator endpoints) differ: `[A-Za-z0-9._-]{1,64}` (`OperatorController.java:54`) and `[A-Za-z0-9][A-Za-z0-9._-]{0,63}` (`LedgerExportController.java:44`).
- Cross-tenant reads: 404 `NOT_FOUND` "Resource not found."; a malformed id also gives 404 (`GatewayExceptionHandler.java`).
- **Registering a consumer:** there is no tenant-registration endpoint. A tenant exists once a token carries it. Budget: config defaults apply (`gateway.budget.default-token-limit: 200000`, `default-cost-ceiling-usd: 5.00`, `window-seconds: 86400`, `HARD_STOP`) until an operator `PUT /admin/budgets/{tenantId}`. There are no per-tenant task-class allow-lists. Per-tenant config exists only for the semantic-cache opt-ins (`gateway.cache.semantic.opt-ins`), risk thresholds, the sensitivity minimum and rate limits (`yml`).

## 4. Config flags that matter for integration (`yml`)

| Name | Default | Effect |
|---|---|---|
| `gateway.routing.models` | `stub-echo,stub-echo-b,stub-private` | ordered model preference; first eligible wins |
| profile `real-provider` | off | wires OpenAI and leaves the stub out (`api/config/CoreWiring.java`) |
| profile `bedrock` | off | adds Bedrock; `GATEWAY_ROUTING_MODELS` default `bedrock-nova-micro` (`application-bedrock.yml`) |
| `gateway.provider.max-attempts` / `retry-backoff` / `call-deadline` | 2 / 250ms / 90s | retry only for NOT_SENT/RETRYABLE_FAILURE |
| `gateway.budget.*` | see §3 | default tenant budget |
| `gateway.rate-limit.mode` / `requests-per-second` / `burst` | LOCAL / 20 / 40 | SHARED uses the cache Redis and falls back to local |
| `gateway.resilience.tenant-max-concurrent` | 8 | → 429 `TENANT_CONCURRENCY_LIMIT` |
| `gateway.sensitivity.default-minimum` / `tenants` | PUBLIC / {} | raises the level per tenant |
| `gateway.risk.annotate-at` / `block-at` | 0.30 / 0.80 | → `risk` field / 422 |
| `gateway.cache.semantic.opt-ins` | {} | semantic cache off |
| `gateway.streaming.max-duration` / `heartbeat` / `buffer-chunks` | 75s / 5s / 64 | stream limits |
| `gateway.limits.max-request-bytes` | 262144 | 413 |
| `gateway.tools.clients` | `{ops-agent-gateway: [queryPrometheus, searchLogs, readRunbook, checkHealth]}` | D1.3.1 per-client tool allow-list (token `azp`, else `client_id`); unlisted → 403 |
| `gateway.tools.max-steps-per-run` / `max-tokens-per-run` | 12 / 40000 | D1.3.1 → 429 `AGENT_RUN_LIMIT` |
| `gateway.egress.allowed-hosts` | `api.openai.com` | provider host allow-list |
| `gateway.outbox.relay.enabled` | false (`GATEWAY_OUTBOX_RELAY_ENABLED`) | Kafka publish off |
| `gateway.export.enabled` | false | ledger export off |
| `gateway.eval.judge.enabled` | false | judge off |
| `gateway.console.allowed-origins` | empty | no CORS |
| `gateway.eval.drift.enabled` / `cron` / `baseline-location` | false (`GATEWAY_EVAL_DRIFT_ENABLED`) / `0 0 3 * * *` UTC / empty (`GATEWAY_EVAL_DRIFT_BASELINE`) | D1.2.4 drift run; calls recorded under tenant `eval-drift` |
| `spring.threads.virtual.enabled` | true | virtual threads |
| `management.tracing.sampling.probability` | 0.1 | trace sampling |

## 5. Events and topics

- Topics (`gateway-adapters/.../kafka/KafkaTopics.java`): `gateway.calls.v1` (6 partitions, 7d), `gateway.budget.v1` (3, 14d), `gateway.prompt-lifecycle.v1` (1, 30d), `gateway.calls.v1.dlq` (3, 30d). No producer for `gateway.budget.v1` found in `core/outbox/OutboxEvents.java`: UNVERIFIED.
- Record key: `tenantId`. Headers: `eventId`, `eventType`, `schemaVersion`. Producer `acks=all` (`.../kafka/KafkaEventPublisher.java`).
- Event types (`OutboxEvents.java`): `gateway.call.recorded`, `gateway.prompt.promoted`, `gateway.prompt.rolled-back`, `gateway.prompt.promotion.refused`.
- Envelope (`docs/contracts/gateway.calls.v1/call-recorded.json`): `eventId, eventType, schemaVersion, tenantId, occurredAt, producedAt, correlationId, payload`.
- `call.recorded` payload (`OutboxEvents.java:49-71`): `ledgerId, status, taskClass, modelKey, provider, isFallback, promptId, promptVersion, resolvedPromptHash, policyVersion, inputTokens, outputTokens, cachedInputTokens, usageSource, estimatedCostUsd, actualCostUsd` (decimal strings), `pricingVersion, region, gatewayLatencyMs, providerLatencyMs, cacheTier, executionCertainty, dataSensitivity`.
- Prompt-lifecycle payload keys (`OutboxEvents.java:41-42`): `promptId, fromVersion, toVersion, candidateChecksum, evalRunId, promotedBy, refusalReason, activeVersion`.
- Delivery is at-least-once; consumers deduplicate on `eventId`.

## 6. Test counts and CI

From one clean `./mvnw -B -ntp verify` on 2026-11-19 (BUILD SUCCESS). gateway-api grew after 2026-11-13 (other increments, plus `StreamCapacityTest`, `ChatEndpointIT.tokenLifetimeIsTheIssuersChoice` and D1.3.1 tool calling).

| Module | Unit (surefire) | Integration (failsafe) |
|---|---|---|
| gateway-core | 343 | — |
| gateway-adapters | 40 | 136 (3 skipped) |
| gateway-api | 97 | 246 (0 skipped) |
| gateway-eval | 18 (1 skipped) | — |
| usage-aggregator | 16 | 16 |
| gateway-console (Vitest, `it(`/`test(` count in `gateway-console/src`) | 18 | Playwright: 7 specs, CI job `e2e` |

Totals (re-run 2026-11-19 after D1.3.1, BUILD SUCCESS): 514 unit + 398 integration + 18 UI; Playwright 7 specs (golden path 4 + SSO 3), now in CI job `e2e` (stub provider, no key; local run 2026-11-18: 7 passed). `docs/PHASE_TRACKER.md` still shows the end-of-Phase-14 totals (464 + 331).
CI (`gh run list`, 2026-11-15): the last green `ci` run is **43708910928** on `4a22b19`, at `https://github.com/<owner>/ai-gateway/actions/runs/43708910928`; the run before it, **43671142174** on `4c6b5c8`, also passed. Run **43444853256** (`2670535`) failed on attempt 1 (`OutboxTransactionalIT`, a race) and passed on attempt 2 with no code change. Run **43421627674** (`e2da3d0`) is `failure`, attempt 1, cause not checked.

## 7. Built / not built / not run live

| Item | State | Evidence |
|---|---|---|
| Stub, OpenAI chat and stream, ledger, idempotency, budget, caches, masking, risk, eval gate, outbox/Kafka, aggregator, console, telemetry | built, in CI | code + counts above |
| Sensitivity routing (13.2), TTFT (13.1), shared rate limiter (13.5) | built | `core/sensitivity/*`, `mig/V10`, `mig/V11`, `core/ratelimit/RateLimiterPort.java` |
| Bedrock adapter | built; tests against a fake endpoint; a live run is UNVERIFIED | `application-bedrock.yml`; `docs/evidence/phase11/` has no live Bedrock capture |
| AWS (Terraform, ECS, RDS, S3) | plan only, never applied | `docs/evidence/phase11/terraform-plan.txt` |
| Ledger export | built against MinIO; S3 live UNVERIFIED | `docs/evidence/phase11/ledger-export.md` |
| SMTP | mail-capture container only; real SMTP not built or run | `CLAUDE.md` Phase 10 |
| Judge (14.1) | built against the stub; live calibration evidence file is uncommitted | `docs/evidence/phase14/judge-calibration-live.txt` (untracked) |
| Security auditor role and console OIDC login (D1.2.3) | built | `api/audit/AuditController.java`, `gateway-console/src/oidc.ts`, `deploy/keycloak/gateway-console-partial-import.json`; `AuditorAccessIT`, `ConsoleOidcLoginIT` (real Keycloak 26.3 in Testcontainers), `e2e/oidc-login.spec.ts` (scripted IdP) |
| Review queue for high-risk and RESTRICTED calls (D1.2.4) | built | `mig/V13__review_queue.sql` (no text columns; DB guard on edits and self-review), `ReviewQueueIT` |
| Drift check against a frozen baseline (D1.2.4) | built; scheduled job off by default; CI runs it on the stub in `EvalDriftIT` | `api/eval/EvalDriftJob.java`, `gateway-eval/src/main/resources/baselines/drift.stub-smoke/v1.baseline.json`, alerts `GatewayEvalDrift`, `GatewayEvalDriftStale` (promtool tests) |
| SageMaker fine-tune | Terraform flag default false; script is a dry run | `CLAUDE.md` Phase 14.2 |
| Tool calling through `/chat` (D1.3.1, ADR-24): forward tools, return tool calls, never run a tool | built against the stub; OpenAI and Bedrock mapping unit-tested only, never run live | `api/chat/ToolRequestValidator.java`, `core/tools/*`, `mig/V14__agent_tool_steps.sql`; `ToolCallingIT`, `ToolStepServiceTest`, `OpenAiToolMappingTest`, `BedrockToolMappingTest`, `PayloadLeakageIT.toolPayloadsDoNotLeak` |

## 8. Sensitivity as callers see it

- Level from detectors (`core/sensitivity/SensitivityClassifier.java:53-59`): `PAYMENT_CARD`, `IBAN`, `US_SSN`, `IN_PAN`, `IN_AADHAAR` → RESTRICTED; `EMAIL`, `PHONE_INTERNATIONAL` → INTERNAL; any other detector type defaults to RESTRICTED (line 34); nothing detected → PUBLIC. A tenant minimum raises the level.
- Models: `max_sensitivity` defaults to `INTERNAL` (`mig/V11__data_sensitivity.sql`); only `stub-private` is `RESTRICTED`, and it has `fallback_eligible = FALSE`. OpenAI and Bedrock rows get the default `INTERNAL`.
- Consequences:
  - In the default stub profile, a request with a card number is routed to `stub-private`.
  - Under `real-provider`, the stub is not wired, so a RESTRICTED request gets **422 `SENSITIVITY_BLOCKED`** unless a real model is given `RESTRICTED` (follows from `CoreWiring.java` + V11; not run here).
  - The 200 response carries no level; the caller sees the level only through the block, and a `/chat/stream` `routed` event names the model.
  - Text is masked before it is sent, so `stub-private` echoes masked text (UNVERIFIED from a capture).

## 9. What a client must send

- Spring AI client: it cannot use the OpenAI-compatible `ChatClient` as-is, because the gateway is not OpenAI-shaped (custom body, required `Idempotency-Key`). Use `RestClient` with `POST /api/v1/chat`, `{taskClass, messages:[{role,content}], settings?}` or `{taskClass, prompt:{promptId, variables}}`, plus a bearer token. Retry only on 503 codes that say "safe to retry", reusing the same key; never retry on 504.
- Python: `requests.post(url, json={...}, headers={"Authorization": "Bearer …", "Idempotency-Key": "<8–128 [A-Za-z0-9._:-]>"})`. For a stream, read SSE events `routed`/`token`/`completed`/`error`.
- `examples/` contains a consumer stand-in (path from `CLAUDE.md`; not read).

## 10. Docs vs code

Rows 1–4 were corrected in the docs in increment Q0.2 (2026-11-14); the code did not change.

| Doc said | Code says | Docs now |
|---|---|---|
| BRD FR-11, TDD §4 step 2, SCHEMA_DESIGN, FLOWS, ARCHITECTURE, IMPLEMENTATION_PLAN 1.6: concurrent same key → `409`/`202` with poll reference | 409 only; no 202 or poll path (`InvocationService.java`) | fixed |
| BRD NFR-01, TDD §9: "service-to-service audience separation" | one audience value; `aud` must *contain* it, so extra audiences are allowed (`SecurityConfig.java:139`) | fixed |
| TDD §4/§9, BRD NFR-01, ARCHITECTURE: "algorithm allow-list" | a single algorithm, RS256 (`SecurityConfig.java:161,166`) | fixed |
| BRD, TDD, PHASE_TRACKER status rows: Phase 13/14 "uncommitted" | committed `699f272`, `2913d46`, `8bf83df`, `2670535` (git log) | fixed |
| TDD §3.3 TaskClass list includes `EMBEDDING` | matches the code; routing support for EMBEDDING over `/chat` is UNVERIFIED | open |
| Expectations of RFC 7807 errors (common for Spring) | problem details disabled; custom `ApiError` JSON | no doc claims 7807 |
| `InvocationView` vs ledger | ledger has `data_sensitivity` and `first_token_ms`; the query API and (D1.1.5) the chat response and stream final event return them | fixed |

## 11. Tool calling (D1.3.1, ADR-24)

Contract: `platform/contracts/gateway/tool-calling.v1.md`. The gateway forwards the caller's tools to the model and
returns the model's tool calls. It never runs a tool, fetches nothing and holds no loop.

- **Request.** `POST /api/v1/chat`, `taskClass: AGENT_TOOL_STEP`, `messages` (not `prompt`), `tools`, header
  `X-Agent-Run-Id`. `Idempotency-Key` as always (ops-agent sends `<runId>:<step>`). Rules in §1a; violations are 400
  `INVALID_TOOLS` before the key is claimed (`api/chat/ToolRequestValidator.java`).
- **Client id.** `azp`, else `client_id`, from the validated JWT (`TenantContextFactory.clientId`); a non-string or
  missing value means no client, which may offer no tool. Allow-list: `gateway.tools.clients` (deny by default).
- **Order in `InvocationService.prepare`.** Rate limit → allow-list (403) → run admission (429, Postgres
  `agent_run_usage`, one conditional upsert) → claim → screening and masking (TOOL turns included) → sensitivity →
  `ModelRouter.routeForTools` (CHAT + TOOL_CALLING; 422 when none) → budget eligibility → **no cache** → reservation →
  provider → failover only to tool-capable models → ledger row (+ run tokens in the same transaction).
- **Ledger (V14).** `agent_run_id`, `tools_offered` (sorted, distinct, comma-joined), `tools_offered_count`,
  `tools_called`, `tool_calls_count`, `finish_reason`. Never arguments, results, schemas or descriptions.
- **Metrics.** `gateway.agent.tool_calls{model, outcome}` (call count from the row). Refusals are counted in
  `gateway.api.errors{code}`. No tool name, run id or tenant label.
- **Providers.** OpenAI: `tools` (function), assistant `tool_calls`, `tool` role with `tool_call_id`; a tool-calls
  answer to a call that offered none is a contract failure. Bedrock Converse: `toolConfig`, `toolUse`, `toolResult`
  (consecutive results in one user turn); `MALFORMED_TOOL_USE` is a contract failure. Stub: `[[stub:toolcall=a,b]]`,
  `[[stub:toolargs=TEXT]]`, `[[stub:toolparallel=N]]` in a USER turn. Catalogue: `TOOL_CALLING` on `stub-echo`,
  `stub-echo-b`, `stub-private`, `openai-gpt-4o-mini`, `bedrock-nova-micro` (V14).
- **Not in v1.** Streaming (`/chat/stream` refuses tools with 400 `INVALID_TOOLS`), `tool_choice`, parallel-call
  settings, tool results other than text, a replay that returns the tool calls.

# ai-gateway — implementation status (as of 2026-11-14)

## What it is
A multi-tenant LLM gateway for internal callers. Every call is checked for identity, budget, risk and data sensitivity, routed to a model, and recorded once in the ledger.
Java 21, Spring Boot 3.x (MVC + SseEmitter, virtual threads), Spring AI, Postgres 16 + pgvector, Redis, Kafka (KRaft).
Design: hexagonal. `gateway-core` uses no frameworks (ArchUnit enforces this). Modules: gateway-core, gateway-adapters, gateway-api, gateway-eval (tests only), gateway-console (React), usage-aggregator (second deployable).

## Phase status
| Phase | Scope | Status |
|---|---|---|
| 0 | Spikes (modules, Testcontainers, FOR UPDATE, Redis Lua, JWT) | done |
| 1 | Stub provider, partitioned append-only ledger, idempotency, JWT/RBAC, cross-tenant 404 | done |
| 2 | Prompt registry (immutable versions, template safety), transactional outbox | done |
| 3 | OpenAI adapter, versioned prices, BigDecimal cost, failure classification (post-send timeout never retried) | done, live run with key |
| 4 | Exact + semantic cache, budget reservation (Postgres FOR UPDATE → Redis projection), Resilience4j | done |
| 5 | Pattern-based detection and masking, risk signalling, egress allow-list, rate limit | done |
| 6 | Evaluation gate on prompt promotion (deterministic property assertions) | done |
| 7 | SSE streaming lifecycle (bounded buffer, one terminal, never retried once started) | done, live OpenAI capture |
| 8 | Outbox relay → Kafka, usage-aggregator, SQL rollups, DLQ with two-person replay | done |
| 9 | React console, ledger explorer, live feed (hint only) | done |
| 10 | Bounded-label metrics, OTel traces, ECS logs, Grafana, alert rules, fault demo | done |
| 11 | Bedrock adapter, ledger export to object storage, distroless images, Terraform (plan only) | built offline, not run on AWS |
| 12 | ops-agent (separate repo) | done in its own repo |
| 13 | Time to first token on streams, data-sensitivity routing (ADR-20), Gatling load test, Helm (verified on kind), shared Redis rate limiter (ADR-21) | done |
| 14 | Advisory LLM judge (ADR-22, calibrated live on 8 items), embedding retrieval harness + SageMaker plan (ADR-23) | built; fine-tune not run |

## CI
- Last green `ci` run: 43708910928 on 4a22b19 (2026-11-15, includes the `exp`-required validator); 43671142174 on 4c6b5c8 before it. 2670535 (run 43444853256) failed on attempt 1 (flaky OutboxTransactionalIT race) and passed on re-run; 4d7966d removes the racy assertion.
- Tests: about 795 run, 4 skipped (tracker, Phase 14 row). Real Postgres and Redis via Testcontainers; no mocked data layer.

## Integration contract (for callers)
- Endpoints: POST /api/v1/chat, POST /api/v1/chat/stream (SSE events: routed → token* → completed | error), GET /api/v1/invocations/{id}.
- Auth: JWT RS256 only. Audience `ai-gateway`. Claims `tenant_id`, `sub`, `roles`, `exp` (required). Clock skew 30s. Signing key comes from either a JWK set URI or a public key file (exactly one).
- Roles: GATEWAY_CONSUMER (chat), GATEWAY_OPERATOR, PROMPT_OWNER, PROMPT_ADMIN.
- Service-to-service calls use the same token shape (role GATEWAY_CONSUMER). There is no separate service audience.
- Tenant comes from the token only. Cross-tenant reads return 404. No tenant registration: the default budget applies until an operator sets one.
- Idempotency-Key header: 8–128 chars, [A-Za-z0-9._:-]+.
  - Same key while in flight → 409 IDEMPOTENCY_IN_PROGRESS.
  - Same key after completion → 200 with status IDEMPOTENT_REPLAY.
  - Same key with a different body → 422 IDEMPOTENCY_KEY_REUSED.
  - There is no 202 and no polling.
- Request: taskClass (SUMMARY|EXTRACTION|REASONING|CLASSIFICATION|EMBEDDING), messages 1–50 (role SYSTEM|USER|ASSISTANT, content ≤32,000 chars), optional settings and prompt{promptId, variables}.
- Response: invocationId, correlationId, status, output, usage{inputTokens, outputTokens, source}, replayOf, cache, risk.
- Errors are plain JSON, NOT problem+json: {code, message, correlationId, invocationId, timestamp, details}. Some carry a Retry-After header.
  - 400 TENANT_OVERRIDE_REJECTED
  - 409 IDEMPOTENCY_IN_PROGRESS, IDEMPOTENCY_UNKNOWN_OUTCOME
  - 413 REQUEST_TOO_LARGE
  - 422 IDEMPOTENCY_KEY_REUSED, RISK_BLOCKED, SENSITIVITY_BLOCKED
  - 429 RATE_LIMITED, BUDGET_BLOCKED, TENANT_CONCURRENCY_LIMIT
  - 502 PROVIDER_CONTRACT_FAILURE
  - 503 NO_ELIGIBLE_MODEL, GOVERNANCE_UNAVAILABLE, OVERLOADED, MODEL_UNAVAILABLE, NOT_SENT, RETRYABLE_FAILURE, STREAM_CAPACITY
  - 504 UNKNOWN_OUTCOME, PARTIAL_STREAM
- Kafka topics: gateway.calls.v1, gateway.budget.v1, gateway.prompt-lifecycle.v1, gateway.calls.v1.dlq.
  - Record key is the tenantId; headers are eventId, eventType, schemaVersion.
  - Payloads carry identifiers and numbers only. Money is a decimal string.
  - Delivery is at-least-once with consumer deduplication.

## Known limits (honest scope)
- Only `stub-private` is cleared for RESTRICTED data. With the real-provider profile, requests containing card numbers, IBANs or national ids get 422 SENSITIVITY_BLOCKED (worked out from config, not run).
- D1.1.5 (2026-11-18): callers now see both. `dataSensitivity` is on the `/chat` 200 body, the stream `completed`/`error` events and `SENSITIVITY_BLOCKED` `details`; `firstTokenMs` is on stream final events only (absent on `/chat` and when no token was produced). An `IDEMPOTENT_REPLAY` response carries no level because its own row is not classified. Additive in `chat-response.v1.json`; tested in `ResponseFieldsIT`, `ConsumerContractIT`, `LedgerCompletenessTest`.
- Not run live: AWS (Terraform plan only), Bedrock calls, SageMaker fine-tune, real SMTP (alerts go to a mail-capture container).
- The Helm chart is reference manifests verified on kind. It is a reference deployment, not production HA.
- Docs vs code: the 202 polling path, service-to-service audience separation and algorithm allow-list were removed from the docs in Q0.2 (2026-11-14); none exist in code. The `aud` check is "contains `ai-gateway`", so extra audiences are allowed.

Source of truth: PLATFORM_FACTS.md in the ai-gateway repo (every fact cites its code file).

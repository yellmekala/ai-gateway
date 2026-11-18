# Text for the platform docs (not applied; paste where it fits)

Source of every statement: reconcile-ai and ai-gateway code and tests as of 2026-11-16, local runs.

## 1. Idempotency key (TDD §5.3 and IMPLEMENTATION_PLAN Q2.1)

The key is `recon:<jobId>:<step>:<attempt>`. `<step>` is the workflow step, today `investigate`. `<attempt>` is 1.
The key is the same on the one transport retry. After an unknown outcome the break cannot be re-investigated until a
person other than the starter records a reference, and the new job then gets a new `jobId` and so a new key.
The key is unique per tenant and replayable only by the subject that sent it.

## 2. Caller rules as built (Q2.2)

- One same-key retry: 503 `NOT_SENT`, `RETRYABLE_FAILURE`, `OVERLOADED`, `MODEL_UNAVAILABLE`; 429 `RATE_LIMITED`,
  `TENANT_CONCURRENCY_LIMIT` when Retry-After fits the deadline.
- 409 `IDEMPOTENCY_IN_PROGRESS`: one recheck after 2 s (the caller's choice). Not an unknown outcome.
- No retry: `GOVERNANCE_UNAVAILABLE`, `PROVIDER_CONTRACT_FAILURE`, `BUDGET_BLOCKED`, `UNKNOWN_OUTCOME`,
  `IDEMPOTENCY_UNKNOWN_OUTCOME`, `KEY_REUSED`, and any transport failure after the request was sent.
- `RISK_BLOCKED` and `SENSITIVITY_BLOCKED`: job fails with no proposal and the break becomes `MANUAL_REVIEW_REQUIRED`.
- `BUDGET_BLOCKED`: job fails with no proposal; the break stays `FAILED_RETRYABLE`; no spend row.

## 3. Re-run guard (Q2.3)

A job that failed with `UNKNOWN_OUTCOME`, `IDEMPOTENCY_UNKNOWN_OUTCOME`, a post-send transport failure, or a node
death mid-call is flagged `outcome_unknown`. Starting another investigation of that break returns 409
`OUTCOME_UNRECONCILED`. `POST /api/v1/investigations/{jobId}/reconcile` (roles APPROVER_L2, SRE_ADMIN; not the starter)
takes an identifier reference of 3 to 64 characters and clears the flag. It writes an audit entry.

## 4. Correlation (Q2.4)

The job row and job JSON carry `gatewayInvocationId` on every outcome that returned one. One spend row names the model
`ai-gateway` with the gateway's token counts. `GET /api/v1/invocations/{id}` on the gateway now also returns
`dataSensitivity` and `firstTokenMs` (absent for non-stream rows). Since D1.1.5 the chat response and stream final events return them too.

## 5. Test names to record in the evidence register

reconcile-ai: `HttpGatewayChatAdapterTest`, `GatewayFailureTest`, `GatewayOutcomeGuardIT`, `GatewayUnknownOutcomeIT`,
`GatewayLedgerCorrelationIT`, `GatewayPolicyRoutingIT`. ai-gateway: `InvocationViewFieldsIT`.

## 6. Limits to state

- The reconcile-ai ITs call a scripted stand-in for the gateway HTTP surface. The refusals themselves are proven
  against the real gateway by its own tests (`GatewayLedgerIT`, `ConsumerContractIT`, `RestrictedNeverReachesPublicModelIT`).
- Q2.7 (one live run, cap 0.05 USD) is not run: no provider key was available. Status: UNVERIFIED.
- `EMBEDDING` over `/chat` returns 200 on the stub; the stub's reply is text, so no embedding vector is shown. UNVERIFIED for real providers.

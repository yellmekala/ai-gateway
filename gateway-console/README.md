# gateway-console

The operator console for `ai-gateway` (Phase 9). React 19, Vite, TypeScript. It is a client of the
protected API and nothing more: the same bearer token, the same RBAC, the same audit rows as `curl`.
There is no console-only endpoint and no server component here.

## What it shows

| Screen | Reads | Writes | Role |
|---|---|---|---|
| usage | `GET /api/v1/usage/rollups` (SQL over the ledger) | — | consumer or operator |
| ledger | `GET /api/v1/invocations?from&to&status&limit&cursor`, `GET /api/v1/invocations/{id}` | — | consumer or operator |
| live | `GET /api/v1/feed` (SSE hints) then the ledger | — | consumer or operator |
| budgets | `GET /api/v1/admin/budgets/{tenant}` | `PUT …` (audited `BUDGET_LIMIT_CHANGED`) | operator |
| prompts | prompts, versions, eval datasets, runs | register, dataset, evaluate, promote | prompt owner or admin |
| audit | `GET /api/v1/audit/policy-decisions`, `/api/v1/audit/events` | — | security auditor |
| review | `GET /api/v1/review-queue` | `POST …/{id}/decision` (closed label, audited `REVIEW_DECIDED`) | risk reviewer (auditor: read only) |

Sign-in: through the identity provider (OIDC authorization code with PKCE, public client `gateway-console`) when
`VITE_OIDC_ISSUER` and `VITE_OIDC_CLIENT_ID` are set, or by pasting a token (local development and CI). Either way the
token is held in the tab's memory only; only the one-time PKCE verifier and state sit in sessionStorage during the
redirect. Realm setup: `deploy/keycloak/gateway-console-partial-import.json`, `scripts/keycloak-console-import.sh`. The console reads its claims to decide which
screens to offer; the gateway decides what is allowed, on every request.

## The live feed is a hint

`/api/v1/feed` is Redis pub/sub behind SSE: no ordering, no replay, no memory of a disconnected
client. The console never shows a feed message as a row. A hint is listed as "unconfirmed" until a
ledger read returns the row, and after every connect or reconnect the console reads the ledger from
its last confirmed time. What you see is the ledger.

## Run

```bash
# the gateway, with this origin allowed (see docs/FEATURE_TESTING_GUIDE.md §9)
GATEWAY_CONSOLE_ORIGINS=http://localhost:5173 java -jar gateway-api/target/gateway-api-*-exec.jar …

cd gateway-console
npm ci
npm run dev            # http://localhost:5173, talks to http://localhost:8080 (VITE_GATEWAY_URL to change)
npm test               # Vitest: error handling, session, SSE parser, reconcile state
npm run e2e            # Playwright golden path against a running gateway (makes real provider calls on real-provider)
```

Money is displayed as the gateway sends it and never added up in the browser: a JavaScript number
is a binary float, and every total on screen is one the gateway computed.

# D1.3.1 tool-calling passthrough, end to end, local (2026-11-19)

Status: **run 2026-11-19, local, free.** Stub provider, no paid call, no cloud. The live model check (step 4) was
**skipped: `OPENAI_API_KEY` was not set** in the environment (checked with `[ -n "$OPENAI_API_KEY" ]`, never echoed).
Live cost: **USD 0.00**.

## 1. Setup (all throwaway, all torn down afterwards)

| Part | How |
|---|---|
| Keycloak 26.3 with the platform realm | `docker compose -p d131-idp -f platform/compose/spikes/keycloak.yaml up -d`, with random admin and client secrets in shell variables (`<redacted>`). Issuer `http://localhost:8190/realms/platform`. |
| Gateway Postgres (pgvector) and two Redis | containers `d131-gw-pg`, `d131-redis-budget`, `d131-redis-cache` on high local ports (the usual Redis ports are in a Windows excluded range) |
| Gateway, stub provider | `java -jar gateway-api/target/gateway-api-0.1.0-SNAPSHOT-exec.jar` on the host, with `GATEWAY_JWT_ISSUER`, `GATEWAY_JWT_JWK_SET_URI` (real Keycloak JWKS), DB and Redis URLs, `MANAGEMENT_SERVER_PORT=9464`. Allow-list is the shipped default: `ops-agent-gateway: [queryPrometheus, searchLogs, readRunbook, checkHealth]`; limits 12 steps and 40000 tokens per run. |
| ops-agent, gateway mode | `java -jar target/ops-agent-0.1.0-SNAPSHOT.jar` with `OPSAGENT_MODEL_MODE=gateway`, `OPSAGENT_GATEWAY_URL=http://localhost:8080`, `OPSAGENT_GATEWAY_TOKEN_URI=<keycloak token endpoint>`, `OPSAGENT_GATEWAY_CLIENT_SECRET=<redacted>`, `OPSAGENT_JWT_JWK_SET_URI=<keycloak certs>`, legacy webhook off, its own Postgres and Mailpit containers, a 20-line Python stub for Prometheus, the fixture log directory, the gateway runbook, gateway readiness on `:9464`. |
| Env check | `OPENAI_API_KEY` is not set anywhere in the launching environment (a count of it in `env` gave 0); no `direct` profile; `GatewayModeConfigTest` guards the configuration. |

Token for `ops-agent-gateway` (client credentials, decoded payload, no secret): `aud=ai-gateway`, `azp=ops-agent-gateway`,
`tenant_id=tenant-a`, `roles=["GATEWAY_CONSUMER"]`. Alertmanager side: client `ops-alertmanager-tenant-a` (role
`OPS_ALERT_SENDER`), secret read through the Keycloak admin API into a temp file, never printed.

## 2. Happy path

Alert: the ops-agent fixture `provider-error-ratio.json`, with two stub script markers added to the `summary`
annotation (the field ops-agent puts in the prompt):
`[[stub:toolcall=readRunbook,queryPrometheus]] [[stub:reply={"findings":[...],"likelyCause":"unknown","confidence":"LOW"}]]`.

```
curl -X POST http://localhost:8095/alerts -H "Authorization: Bearer <redacted>" -H 'Content-Type: application/json' --data @alert3.json
-> 202 {"intake":["STARTED"]}
```

Result: **PASS.**

- Run `73495449-...` ended `DONE`, `steps=3`, `tool_calls=2`, `mailed=t`, tenant `tenant-a`; one triage email in Mailpit.
- ops-agent `tool_audit`: `readRunbook {"alertName": "string(0)"} 26 OK` and `queryPrometheus {"promql": "string(0)"} 46 OK`,
  caller `alertmanager`. Argument shape only, no value. (The stub's scripted arguments are `{"step":N}`, so the real
  tools got empty arguments and `readRunbook` answered "refused: not an alert name"; the round trip and the audit are
  what is proven here, not triage quality.)
- Gateway `invocation_ledger`, one row per step, same `agent_run_id`:

| idempotency_key | task_class | status | tools_offered | tools_called | calls | finish | in/out tokens |
|---|---|---|---|---|---|---|---|
| `<run>:1` | AGENT_TOOL_STEP | OK | checkHealth,queryPrometheus,readRunbook,searchLogs | readRunbook | 1 | TOOL_CALLS | 240/5 |
| `<run>:2` | AGENT_TOOL_STEP | OK | same | queryPrometheus | 1 | TOOL_CALLS | 248/5 |
| `<run>:3` | AGENT_TOOL_STEP | OK | same | (none) | 0 | STOP | 260/6 |

  The ledger has no column for arguments, results or schemas (column list checked); `tools_*` hold names only. The
  tool arguments do not appear in the gateway log. `agent_run_usage` shows 3 steps, 764 tokens for the run.
- **Allow-list names:** ops-agent sent exactly `checkHealth, queryPrometheus, readRunbook, searchLogs` (the camelCase
  `@Tool` method names); the gateway admitted them against `ops-agent-gateway`, so the names match.

### Bug found and fixed (ops-agent)

First attempt: run 1 `FAILED/GATEWAY_UNAVAILABLE`, 0 tool calls, although the gateway had answered 200 with
`TOOL_CALLS`. Cause: `GatewayChatModel.toResponse` required `"status":"SUCCEEDED"`, which is what the contract example
showed, while the real gateway answers `"status":"OK"` (schema `chat-response.v1.json`: `OK`, `FALLBACK_OK`,
`CACHE_HIT_*`, `IDEMPOTENT_REPLAY`, `CACHE_DEGRADED`). The fake gateway in `GatewayModeIT` had copied the contract
example, so the shared misreading hid it (ADR-0003 had flagged exactly this risk). Fix: `GatewayChatModel.SUCCESS_STATUSES`
accepts the schema values plus `SUCCEEDED`; the platform contract example now says `OK` and `PROVIDER_REPORTED`; tests
`successStatuses` and `idempotentReplayWithoutToolCalls` added, fixtures switched to `OK`. ops-agent `mvn verify`:
26 unit + 28 IT, 0 failures.

A second observation: with the stub's default plain-text answer, the next run failed at step 3 with
`JsonParseException` (the stub's final text is not the JSON report). The `[[stub:reply=...]]` marker fixes that for the
proof; it is a stub limitation, not a bug in either service.

## 3. Error paths (curl to the gateway, real Keycloak token, client `ops-agent-gateway`)

| Case | Expected | Observed |
|---|---|---|
| tool `dropDatabase` not on the allow-list | 403 TOOL_NOT_ALLOWED | **403 TOOL_NOT_ALLOWED** |
| client `svc-reconcile-tenant-a` (not on the allow-list) offers `queryPrometheus` | 403 TOOL_NOT_ALLOWED | **403 TOOL_NOT_ALLOWED** |
| tool name `bad name!` | 400 INVALID_TOOLS | **400 INVALID_TOOLS** |
| `parameters` a string, and `{"type":"array"}` | 400 INVALID_TOOLS | **400 INVALID_TOOLS** (both) |
| `tools` with `taskClass SUMMARY` | 400 INVALID_TOOLS | **400 INVALID_TOOLS** |
| no `X-Agent-Run-Id` | 400 INVALID_TOOLS | **400 INVALID_TOOLS** |
| `tools` on `/api/v1/chat/stream` | 400 INVALID_TOOLS | **400 INVALID_TOOLS** |
| 13 steps on one `X-Agent-Run-Id`, distinct keys | 12 x 200, 13th 429 | **steps 1-12 200, step 13 429 AGENT_RUN_LIMIT**; 12 ledger rows for the run (the refused step has none) |
| same key as step 1 again | replay, no tool calls | **200, status IDEMPOTENT_REPLAY, finishReason TOOL_CALLS, no `toolCalls`** (the known edge) |
| catalogue changed so no model has TOOL_CALLING (`update model_descriptor set capabilities='{CHAT,STREAMING}' where provider='STUB'`, reverted afterwards) | 422 TOOLS_NOT_SUPPORTED | **422 TOOLS_NOT_SUPPORTED**, ledger row `PROVIDER_CONTRACT_FAILURE`, nothing sent |

Note: a run id shorter than 8 characters is rejected 400 `INVALID_REQUEST` by header validation (8 to 128 characters),
which is distinct from `INVALID_TOOLS`. ops-agent uses a UUID, so it is unaffected.

Restricted data (a card number) with tools returned 200 on `stub-private`, which advertises TOOL_CALLING; not an error case.

### ops-agent mapping of gateway errors

- **422 observed end to end:** an alert sent while the catalogue had no tool-capable model gave run `FAILED`,
  `stop_reason GATEWAY_TOOLS_NOT_SUPPORTED`, 1 step, 0 tool calls, `mailed=t`. PASS.
- 403 and 429 AGENT_RUN_LIMIT were not driven end to end (the run id is a server-side UUID, and the allow-list needs a
  gateway restart). Covered by `GatewayModeIT` (403 gives `FAILED/GATEWAY_TOOL_NOT_ALLOWED`, 429 on step 2 gives
  `STOPPED/GATEWAY_RUN_LIMIT`) against the fake gateway, whose status codes and problem codes match what the real
  gateway returned above.
- **Idempotent replay without `toolCalls`:** ops-agent treats `TOOL_CALLS` with no `toolCalls` as a bad response, that
  is `GATEWAY_UNAVAILABLE`: the run fails and nothing is redone (new unit test). It cannot occur in normal operation:
  the key is `<runId>:<step>` and recovery never resubmits a run that made a model call.

## 4. Live check

Skipped in the stub run (`OPENAI_API_KEY` not set). Done later the same day: see section 7 (USD 0.000392).

## 5. Teardown

Gateway and ops-agent java processes stopped by PID; the Python stub stopped; containers `d131-*` and the Keycloak
compose project removed; temp secret files deleted. No `java` process remained.

## 6. Not covered

(A real model was covered later, section 7.) ops-agent driving a 403 or 429 against the real gateway; Alertmanager's own oauth2 login (the token was
fetched with curl); the ops-agent Docker image (it ran as a jar on the host).

## 7. Live run (gpt-4o-mini)

Approved live check, run 2026-11-19, after the stub run above. Same setup (Keycloak with the platform realm and throwaway
secrets, gateway, ops-agent in gateway mode, stub Prometheus, fixture logs, gateway runbook, Mailpit), with one change:
the gateway ran with the `real-provider` profile (`gateway.routing.models=openai-gpt-4o-mini`, which carries
`TOOL_CALLING` since V14). The key was loaded from the gateway's `.env` into the gateway process only; ops-agent's
environment had no `OPENAI_API_KEY`. Neither service log contained a key (checked with a count, nothing printed).
Per-run limits stayed on (12 steps, 40000 tokens).

| Item | Result |
|---|---|
| Model | `openai-gpt-4o-mini` (provider OpenAI) |
| Alert | the synthetic `provider-error-ratio.json` fixture (`GatewayProviderErrorRatio`), one run, sent with the Keycloak alert-sender token: 202 |
| Steps | 2 |
| Tool calls | 3, all in step 1 (parallel): `checkHealth`, `queryPrometheus`, `readRunbook`; executed and audited by ops-agent |
| Final status | `DONE`, `mailed=t`, report parsed (no parse failure, no stop reason) |
| Tokens (ledger, `PROVIDER_REPORTED`) | input 1771 (665 + 1106), output 210 (107 + 103) |
| Cost at USD 0.15 / 1M in, 0.60 / 1M out | USD 0.000392 (gateway's own `actual_cost_usd` sums to 0.000392 too) |
| Runs / bugs | 1 run; no second run needed; no bug found, no code change |

Ledger rows (same `agent_run_id`):

| step | task_class | status | tools_called | calls | finish | in/out |
|---|---|---|---|---|---|---|
| 1 | AGENT_TOOL_STEP | OK | checkHealth,queryPrometheus,readRunbook | 3 | TOOL_CALLS | 665/107 |
| 2 | AGENT_TOOL_STEP | OK | (none) | 0 | STOP | 1106/103 |

`tools_offered` was the four allow-listed names on both rows. Ledger columns hold names only; `agent_run_usage` shows
2 steps, 1981 tokens (well inside 40000). ops-agent `tool_audit`: three rows, outcome `OK`, caller `alertmanager`,
argument shape only (`{"alertName": "string(25)"}`, `{"promql": "string(146)"}`, `{"service": "string(7)"}`), result sizes
847, 47 and 149 characters. The real model chose meaningful arguments, unlike the stub's empty ones.

Report (one triage email in Mailpit): three findings (the alert's 100% failure claim, the Prometheus ratio 0.87 from the
stub, gateway health UP), a likely cause (provider incident or contract failure), confidence HIGH, then the quoted
runbook section, evidence links and a run footer ("read-only tools, changed nothing"). Triage quality is only as good as
the stub Prometheus data; the point proven is the real round trip: OpenAI tool call mapping, tool result turn, final JSON
report parsed.

Live total across D1.3.1: USD 0.000392 of the approved USD 0.25 cap. Everything (java processes by PID, the Python stub,
`d131-*` containers, the Keycloak project and network, temp secret files) was torn down.

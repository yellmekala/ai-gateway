# sibling-consumer (plan 11.8, stand-in)

This is a minimal consumer that calls the gateway the way the sibling reconciliation project will. It is a separate
Maven project, outside the gateway's reactor and not a gateway module. It shares no code with the gateway: the
contract is HTTP only.

**Why a stand-in.** Plan 11.8 says the sibling project's golden path passes through the gateway. When Phase 11 was
built, the sibling project (`reconcile-ai`) made no model calls and was not under version control, so there was no
golden path to route. This project builds and proves the consumer side. Adopting it in the sibling is one change:
replace its provider `ChatModel` bean with `GatewayChatModel`. The sibling's advisors stay as they are.

| Class | What it is |
|---|---|
| `GatewayChatModel` | A Spring AI `ChatModel` that sends `POST /api/v1/chat` with a bearer token and an idempotency key. It never names a model or a tenant. |
| `GatewayCallException` | Carries the gateway's error code. `retryable()` is true only when resending the same key cannot charge twice. `UNKNOWN_OUTCOME` is never retryable. |
| `ReconInvestigation` | One break investigated in three calls: classification, extraction and summary. The keys come from the run id, so re-running the investigation replays instead of re-charging. |

The tests run in the `ci` workflow, in the `sibling-consumer` job:

```bash
./mvnw -B -ntp -f examples/sibling-consumer/pom.xml verify      # unit tests against a fake gateway

# golden path against a running gateway (demo/up.sh), stub provider, no key:
GATEWAY_URL=http://localhost:8080 GATEWAY_TOKEN="$(scripts/dev-token.sh tenant-sibling-1 | tail -1)" \
  ./mvnw -B -ntp -f examples/sibling-consumer/pom.xml verify
```

A replay returns `gateway.replayOf` and no text. The gateway stores no response text, so if the consumer needs an
answer a second time, it must keep its own copy.

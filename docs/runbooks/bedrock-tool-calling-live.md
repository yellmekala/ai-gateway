# Bedrock tool calling: live run (PENDING real-AWS run)

Status: **PENDING.** Code is done and proven against a local fake of the Converse endpoint
(`BedrockToolCallingIT`, `BedrockToolCallingGatewayIT`, `BedrockToolMappingTest`). No real AWS call has been made, so the
wire shapes (`toolConfig`, `toolUse`, `toolResult`, `stopReason`) are written from the Converse API reference, not
recorded. This run replaces that assumption with a measurement.

## What it needs

- An AWS identity with `bedrock:InvokeModel` on the model, credentials from the default chain (environment, shared
  profile, or a task role). The gateway has no key setting.
- Model access granted for **Amazon Nova Micro** (`amazon.nova-micro-v1:0`) in the region used.
- The region: `AWS_REGION` for the live test, `GATEWAY_BEDROCK_REGION` for the gateway (default `us-east-1`). Leave
  `GATEWAY_BEDROCK_ENDPOINT` empty so the SDK derives `bedrock-runtime.<region>.amazonaws.com`.

Cost: a two-step loop is a few hundred tokens, well under one US cent. Ask the owner before running.

## The one command

From the repository root, with credentials already in the shell (never paste a key into a file or a log):

```
GATEWAY_BEDROCK_LIVE=true AWS_REGION=us-east-1 ./mvnw -B -ntp -pl gateway-adapters verify -Dit.test=BedrockToolCallingLiveIT -Dtest=NoSuch -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false
```

Without `GATEWAY_BEDROCK_LIVE=true` the test is skipped, which is what CI sees.

## Pass criteria

1. Step 1 finishes `TOOL_CALLS` with a `getServiceStatus` call (a real `toolUseId`, JSON input) and provider-reported usage.
2. Step 2, sent with the assistant `toolUse` turn and the `toolResult` turn, finishes `STOP` with non-empty text.
3. No `BedrockResponseException`. A difference from the fakes (field name, stop reason, turn order rule) is an ADR-15 entry
   plus a fixture correction in `BedrockToolCallingIT`.

## Optional: through the gateway

Run the gateway with `--spring.profiles.active=bedrock` (no `GATEWAY_BEDROCK_ENDPOINT`), then send an
`AGENT_TOOL_STEP` request as in `contracts/gateway/tool-calling.v1.md` with a client on the tool allow-list. Expect the
ledger rows to show `provider = BEDROCK`, `finish_reason = TOOL_CALLS`, tool names and counts only.

## After the run

Record the date, region, model and the pass result here and in the platform evidence register, change PENDING to the
result, and keep the note that the free fakes remain the CI proof.

# Events

Topics, contracts, delivery guarantees, and the operational policy around them. Arrives in Phase 8;
the outbox that feeds it exists from Phase 2 and is useful without a broker.

Companion docs: [FLOWS.md](FLOWS.md) §8, [SCHEMA_DESIGN.md](SCHEMA_DESIGN.md) §10,
[SYSTEM_DESIGN.md](SYSTEM_DESIGN.md) ADR-8 and ADR-9.

---

## 1. Guarantees — stated before the contracts

| Property | Guarantee | Consequence for consumers |
|---|---|---|
| Delivery | **At-least-once** | Every consumer must be idempotent by `eventId` |
| Ordering | Per partition only, keyed by `tenantId` | No cross-tenant ordering. Do not assume global sequence |
| Duplication | Expected, not exceptional | Relay may publish and fail before marking; the row is retried |
| Single delivery | **Never claimed** | Any design that needs each event delivered once only is wrong for this system |
| Loss | Prevented by the outbox, not by the broker | An unpublished row stays in Postgres until published |
| Payload | Identifiers and numbers only | No prompt text, no response text, no masked values, ever |

The outbox is what makes the loss guarantee true: the ledger row and the outbox row commit in the
same Postgres transaction, so there is no window in which a call is charged but unreported, or
reported but uncharged. The broker never becomes the source of truth — the ledger is (ADR-4).

---

## 2. Topics

| Topic | Partitions | Key | Producer | Consumers | Retention |
|---|---|---|---|---|---|
| `gateway.calls.v1` | 6 | `tenantId` | outbox relay | `usage-aggregator` | 7 days |
| `gateway.budget.v1` | 3 | `tenantId` | outbox relay | `usage-aggregator`, alerting | 14 days |
| `gateway.prompt-lifecycle.v1` | 1 | `tenantId` | outbox relay | audit consumers | 30 days |
| `gateway.calls.v1.dlq` | 3 | `tenantId` | consumer | operator-driven replay | 30 days |

Keying by `tenantId` gives per-tenant ordering, which is the only ordering that matters here —
rollups aggregate within a tenant, and no consumer reasons across tenants.

**Topic ownership.** The producer side creates the topics (`KafkaTopics.ensure`, retried by the relay so the gateway starts with the
broker down), with the partition counts and retention above. Run the broker with `auto.create.topics.enable=false`: with it on, a
consumer that starts first causes the broker to create `gateway.calls.v1` with one partition and the broker's default retention, and
the topic stays that way. The aggregator does not create topics.

---

## 3. Envelope

Every event shares one envelope, so consumers can route and deduplicate before understanding the
payload:

```json
{
  "eventId": "550e8400-e29b-41d4-a716-446655440000",
  "eventType": "gateway.call.recorded",
  "schemaVersion": 1,
  "tenantId": "TENANT_DEMO",
  "occurredAt": "2026-09-19T10:14:22.481Z",
  "producedAt": "2026-09-19T10:14:23.002Z",
  "correlationId": "7c9e6679-7425-40de-944b-e07fc1f90ae7",
  "payload": { }
}
```

`occurredAt` is when the fact happened (the ledger row's `created_at`); `producedAt` is when the
relay published it. The gap between them is publication lag, and it is monitored — a growing gap
means the relay is behind, which is an operational signal a single timestamp would hide.

---

## 4. `gateway.calls.v1`

One event per ledger row. This is a **projection of the ledger**, not a second record of truth.

```json
{
  "eventType": "gateway.call.recorded",
  "payload": {
    "ledgerId": "…",
    "status": "OK",
    "taskClass": "SUMMARY",
    "modelKey": "provider-a/model-medium",
    "provider": "PROVIDER_A",
    "isFallback": false,
    "promptId": "recon.root-cause",
    "promptVersion": 3,
    "resolvedPromptHash": "9f2c…",
    "policyVersion": "2026-09",
    "inputTokens": 1842,
    "outputTokens": 311,
    "cachedInputTokens": 0,
    "usageSource": "PROVIDER_REPORTED",
    "actualCostUsd": "0.00421500",
    "pricingVersion": "2026-09",
    "region": "ap-south-1",
    "gatewayLatencyMs": 38,
    "providerLatencyMs": 1174,
    "cacheTier": "NONE",
    "executionCertainty": "EXECUTED",
    "dataSensitivity": "INTERNAL"
  }
}
```

**What is deliberately absent:** the prompt, the response, the masked values, the variable bindings,
the subject's identity beyond what the tenant already knows. `resolvedPromptHash` lets a consumer
correlate identical prompts without ever seeing one — which is the entire point of putting a hash
there instead of text.

`dataSensitivity` (13.2, `ENUM_NAME`, added within v1; absent when the row has no level) is the level the gateway
gave the request, never what the detectors matched. Consumers that ignore unknown fields are unaffected.

`EventPayloadPrivacyTest` asserts that no field in any published payload can carry free text. It is
release-blocking. A field added later that could hold content fails the build.

---

## 5. `gateway.budget.v1`

```json
{
  "eventType": "gateway.budget.threshold.crossed",
  "payload": {
    "windowStart": "2026-09-19T00:00:00Z",
    "windowSeconds": 86400,
    "thresholdPct": 80,
    "consumedPct": 83.4,
    "settledCostUsd": "41.70000000",
    "activeReservedCostUsd": "1.20000000",
    "costCeilingUsd": "50.00000000",
    "enforcement": "HARD_STOP"
  }
}
```

Other event types on this topic: `gateway.budget.exhausted`,
`gateway.budget.reservation.reconciled` (carrying the reason — unprojected, expired, or
unknown-outcome resolution), `gateway.budget.projection.rebuilt`.

Threshold events are **edge-triggered**, published once per threshold per window. Level-triggered
publication would produce a stream of near-identical events during sustained high usage and train
operators to ignore the topic.

---

## 6. `gateway.prompt-lifecycle.v1`

```json
{
  "eventType": "gateway.prompt.promoted",
  "payload": {
    "promptId": "recon.root-cause",
    "fromVersion": 2,
    "toVersion": 3,
    "candidateChecksum": "4b1d…",
    "evalRunId": "…",
    "scorePct": 94.5,
    "thresholdPct": 90.0,
    "promotedBy": "prompt-owner-1"
  }
}
```

Also `gateway.prompt.rolled-back` and `gateway.prompt.promotion.refused` — the refusal is as much an
audit fact as the promotion, and a topic that only carries successes is an incomplete record.

**Built (Phase 7).** A stream ends in exactly one ledger row and therefore one `gateway.call.recorded` outbox event, with status
`OK`, `PARTIAL_STREAM`, `UNKNOWN_OUTCOME` or a failure status. There is no event per token and none for a stream starting: the
event describes the terminal fact only, with identifiers, counts and the usage label, never text.

**Built (Phase 6).** `evalRunId`, `scorePct` and `thresholdPct` are present on `gateway.prompt.promoted` when the
promotion was cleared by a run. They are absent on `gateway.prompt.rolled-back`: a rollback to a version that was
active before needs no run. The refusal event carries `refusalReason`, which now includes `EVAL_REQUIRED`,
`EVAL_RUN_NOT_FOUND`, `EVAL_RUN_FOR_OTHER_VERSION`, `EVAL_CHECKSUM_MISMATCH` and `EVAL_NOT_PERMITTED`.

---

## 7. Schema evolution

| Change | Allowed within a version? | Rule |
|---|---|---|
| Add an optional field | Yes | Consumers ignore unknown fields |
| Add a required field | No | New topic version |
| Remove a field | No | New topic version |
| Rename a field | No | New topic version |
| Change a type | No | New topic version |
| Add an enum value | Yes, with care | Consumers must handle unknown values rather than fail. Tested explicitly |

Version lives in the topic name **and** in the envelope. During a version migration both topics run
in parallel; the producer dual-writes, consumers migrate independently, and the old topic is retired
only after every consumer group has been observed on the new one.

The enum-value rule is the one that bites in practice. `InvocationStatus` will gain values as phases
land, and a consumer that switches exhaustively on it will break on first encounter with a new one.
Consumers treat unknown statuses as "record it, do not classify it", and a test asserts that.

---

## 8. Consumer contract — `usage-aggregator`

**Idempotency.** Deduplicate by `eventId` with a processed-events table and a retention window
matching the topic. Rollup upserts are commutative — a duplicate must not double-count.

**Ordering tolerance.** A late event for a closed time bucket reopens and corrects that bucket
rather than being dropped. Rollups are eventually correct, never authoritative; the ledger answers
any question where correctness matters.

**Failure handling.**

| Failure | Action |
|---|---|
| Environment (database or transaction unavailable, timeout, DLQ broker unreachable) | Retry **without limit** with capped backoff, do not commit the offset, dead-letter nothing. The retry budget does not apply: it is not the event's fault, and dead-lettering a backlog because Postgres restarted would be a self-inflicted outage |
| Event-specific processing failure (for example a numeric value the rollup column cannot hold) | Retry within the budget (3 attempts by default), then dead-letter as `PROCESSING_FAILED:<ExceptionName>`, commit the offset, alert |
| Poison (unparseable, schema-incompatible, key disagrees with the envelope tenant) | Publish to DLQ at once, commit the offset, alert |
| Unknown enum value | Record with the raw value, do not classify, do not fail |
| Duplicate | Silently ignore — expected |

**Lag** is monitored and alerted with a named owner. Sustained lag is a symptom, not an incident by
itself — the serving path is unaffected by definition (FLOWS §8).

---

## 9. Dead-letter policy

A DLQ that nobody owns is a data loss mechanism with extra steps. The policy:

| Aspect | Rule |
|---|---|
| Entry | After the configured retry budget, or immediately on a non-retryable parse failure |
| Payload | The original envelope plus failure reason, attempt count and first-failure timestamp |
| Alerting | Fires on first entry, not on a threshold. One DLQ event means something is wrong |
| Ownership | Named in the runbook. Unowned alerts are disabled alerts |
| Replay | **Two-person rule.** One person (role `PLATFORM_OPERATOR`) requests it with a ticket; a *different* person (role `PLATFORM_ADMIN`) approves it, and only the approval acts. Never automatic — the original failure may recur or the data may now be stale |
| Discard | Same two-person rule, plus a reason **code** (`NOT_RECOVERABLE`, `TEST_DATA`, `SUPERSEDED`, `OTHER`; never free text, because sentences can hold content) and a ticket id. Writes an audit row naming who requested, who approved, and why |
| Retention | 30 days, longer than the source topic, so a DLQ event outlives the data that produced it |

**Poison events in the outbox** (publish attempts past the threshold) follow the same shape on the
producer side: they stop being retried, raise an owned alert, and require an explicit decision. They
are never silently dropped, because an outbox row that vanishes is a call that was charged and never
reported — the exact failure the outbox exists to prevent.

### 9.1 As built (Phase 8)

- **Where the record lives.** The failed record stays on `gateway.calls.v1.dlq`, byte for byte, with the failure
  in headers: `dlq.reason`, `dlq.attempts`, `dlq.firstFailureAt`, `dlq.sourceTopic`, `dlq.sourcePartition`,
  `dlq.sourceOffset`. The envelope is not wrapped, so a replay republishes exactly what failed. The aggregator's
  `dead_letter` table holds workflow state and positions only — never the payload.
- **States.** `PENDING` → `REPLAY_REQUESTED` or `DISCARD_REQUESTED` → `REPLAYED` or `DISCARDED`. A reject
  (by either person) returns the entry to `PENDING` with nothing done.
- **Different person.** Compared on the token subject, so one person holding both roles still cannot approve their
  own request (403 `DLQ_SELF_APPROVAL`). A CHECK constraint on the table refuses it even if the code were wrong.
- **Replay order.** Republish to the source topic with a `replayOf` header, *then* mark `REPLAYED`. If the mark
  fails the request stays open and a retry republishes — a duplicate the consumer's deduplication absorbs. The
  other order could record a replay that never happened.
- **Alert.** The first dead letter logs at ERROR with `owner=<aggregator.alert-owner>` and increments
  `aggregator.events{outcome=dead_lettered}`. The reason is a code; record contents are never logged.
- **Runbook, in order.** (1) Read the entry (`GET /api/v1/admin/dlq/{id}`): reason code, attempts, positions.
  (2) Decide: a code or data fault in the producer → fix it first, then replay; junk → discard with a reason code.
  (3) Request, with the ticket. (4) A second person approves or rejects. (5) After a replay, confirm the entry in
  `aggregator.events{outcome=applied}` and that no new dead letter appeared for the same record.
- **Outbox requeue is not DLQ replay.** Requeuing a poisoned *outbox* row is single-operator and audited
  (`OUTBOX_EVENT_REQUEUED`): it republishes the gateway's own fact, and consumers deduplicate. A DLQ replay re-feeds
  an event a consumer already refused, so it takes two people. There is deliberately no discard endpoint for
  outbox rows: an outbox row is the only report of a charged call.
- **Schema compatibility.** Producers may add optional fields within a version; consumers ignore unknown fields and
  record unknown enum values raw. A `schemaVersion` the consumer does not support is poison
  (`SCHEMA_INCOMPATIBLE`). The fixture `docs/contracts/gateway.calls.v1/call-recorded.json` is read by both the
  producer's test and the aggregator's tests; the modules share no code.

---

## 10. What is not an event

Worth stating, because the temptation is real:

| Not published | Why |
|---|---|
| Prompt or response content | ADR-8. Topic retention is not a data-protection boundary |
| Masked values or detector matches | Publishing what the detector caught defeats the detector |
| Cache contents | The cache is not an audit source and has its own controls |
| Console live-feed updates | Redis pub/sub, best-effort, no ordering or replay guarantee, never authoritative |
| Individual reservation transitions | Too chatty; reconciliation outcomes are published, intermediate states are not |
| Health or readiness changes | Metrics and alerts, not business events |

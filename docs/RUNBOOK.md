# Runbook — one section per alert

Every rule in `deploy/prometheus/rules/gateway.rules.yml` carries `owner`, `severity` and a `runbook` annotation
that links here. Alertmanager routes on `owner` to the team mailbox (`<owner>@gateway.invalid`). In the
demonstration stack the SMTP server is Mailpit, which captures mail and delivers nothing.

| Alert | Owner | Severity | Fires when |
|---|---|---|---|
| [GatewayBudgetDenials](#gatewaybudgetdenials) | budget-oncall | ticket | any `BUDGET_BLOCKED` row in the last 2m |
| [GatewayUnknownOutcomesHeld](#gatewayunknownoutcomesheld) | budget-oncall | ticket | a reservation held in `UNKNOWN_OUTCOME` for 30s |
| [GatewayBudgetReconcileStale](#gatewaybudgetreconcilestale) | budget-oncall | page | no clean reconciliation for 60s, for 15s |
| [GatewayGovernanceUnavailable](#gatewaygovernanceunavailable) | budget-oncall | page | any `GOVERNANCE_UNAVAILABLE` row in the last 1m |
| [GatewayProviderErrorRatio](#gatewayprovidererrorratio) | gateway-oncall | page | more than 20% of a model's provider calls failed (2m rate), for 30s |
| [GatewayBreakerOpen](#gatewaybreakeropen) | gateway-oncall | ticket | a model's circuit breaker is open |
| [GatewayCacheDegraded](#gatewaycachedegraded) | gateway-oncall | ticket | any call bypassed an unavailable cache in the last 2m |
| [GatewayTargetDown](#gatewaytargetdown) | gateway-oncall | page | Prometheus cannot scrape a gateway, for 15s |
| [GatewayOutboxLag](#gatewayoutboxlag) | usage-platform-oncall | ticket | the oldest unpublished event is older than 30s, for 15s |
| [GatewayOutboxPoisoned](#gatewayoutboxpoisoned) | usage-platform-oncall | ticket | any poisoned outbox row |
| [AggregatorConsumerLag](#aggregatorconsumerlag) | usage-platform-oncall | ticket | the aggregator is more than 100 records behind, for 1m |
| [AggregatorDeadLetters](#aggregatordeadletters) | usage-platform-oncall | ticket | any dead-lettered event in the last 5m |

**The thresholds and `for` durations are sized to the demonstration** (scrape every 5s, reconciliation every 15s,
unknown outcomes settled after 2m instead of 24h) so `demo/run_faults.sh` sees each rule fire within minutes. They
are starting values, not values tuned against production traffic. Each rule has a firing and a quiet case in
`gateway.rules.test.yml`, run by `promtool test rules` in CI.

**Where to look, for every alert.** The dashboard *AI Gateway* (Grafana, folder "AI Gateway") for the shape;
the ledger (`GET /api/v1/invocations`, operator console) for the rows; Jaeger for one call's trace, found by the
`gateway.correlation_id` attribute or the `traceId` field of a log line. Metrics have no tenant label, by design:
which tenant is in the ledger and the rollups, not in Prometheus.

**What never to do, for every alert.** Never retry or replay a call that ended `UNKNOWN_OUTCOME`. Never make the
budget fail open to "restore service". Never add a tenant label to a metric to make an alert more specific.

---

## GatewayBudgetDenials

**Means.** At least one call was refused with `429 BUDGET_BLOCKED`: a tenant has used its window. This is policy
working, which is why it is a ticket and not a page.

**Check.** Which tenants: ledger rows with status `BUDGET_BLOCKED` in the window (operator console, ledger
explorer). Their budget: `GET /api/v1/admin/budgets/{tenant}` — `settledTokens`, `reservedTokens`,
`availableTokens`. Is it one tenant at its limit (expected), or many at once (a limit change, a runaway client, or
the reconciler double-counting — see the reconciliation panel)?

**Act.** A limit that is wrong is changed by an operator with `PUT /api/v1/admin/budgets/{tenant}`; the change is
audited (`BUDGET_LIMIT_CHANGED`). A runaway client is the tenant's to fix.

**Do not.** Raise a limit without the tenant owner's agreement. Clear reservations by hand.

## GatewayUnknownOutcomesHeld

**Means.** A provider call timed out after the request was sent. The gateway cannot know whether the provider did
the work, so it recorded `UNKNOWN_OUTCOME`, held the reservation and returned `504`. It did **not** retry and did
**not** fail over: either could charge the tenant twice for one logical call.

**Check.** `gateway_budget_reservations_held{state="UNKNOWN_OUTCOME"}` and
`gateway_budget_unknown_oldest_age_seconds`. The ledger rows with status `UNKNOWN_OUTCOME`, by model. Many at once
for one model is a provider incident (see GatewayProviderErrorRatio); a steady trickle is a deadline set too short.

**Act.** Held reservations are settled at their estimate when the policy window ends (`unknown-policy-window`:
24h by default, 2m in the demonstration stack). If the provider's own usage records show the call, the tenant's
spend is already covered by the estimate.

**Do not.** Retry the call on the tenant's behalf. Release the reservation early to free capacity.

## GatewayBudgetReconcileStale

**Means.** The reconciler, which repairs the Redis budget projection from Postgres, has not completed a clean
run for over a minute. Budget decisions are still made (Postgres is the authority), but the projection may be
drifting, and a stranded reservation is not being released.

**Check.** `gateway_budget_reconcile_runs_total` by `outcome`: `failed` means it could not run at all (usually the
budget Redis or Postgres is unreachable — check GatewayGovernanceUnavailable); `partial` means some tenants were
repaired and some were not. Gateway logs at WARN from `BudgetReconcilerJob`, with the trace id.

**Act.** Restore the store that is down. The next clean run resets the age; repairs it made show in
`gateway_budget_reconcile_repairs_total` by `kind`.

**Do not.** Flush the budget Redis to "start clean": the projection is rebuilt from Postgres, but in-flight
reservations would be refused until it is.

## GatewayGovernanceUnavailable

**Means.** Calls are being refused with `503 GOVERNANCE_UNAVAILABLE` because the budget store cannot be reached.
Budget fails **closed**: with no way to check or reserve capacity, the gateway refuses rather than spends. Every
tenant is affected, so this pages. Readiness reports `503` at the same time, so a load balancer stops sending.

**Check.** `docker compose ps redis-budget` (demonstration) or the managed Redis's health. The readiness probe on
the management port: `curl :9464/actuator/health/readiness`.

**Act.** Restore the budget Redis. Calls succeed again as soon as it answers; the reconciler then repairs the
projection from Postgres.

**Do not.** Turn budget enforcement off. Make the budget fail open to match the cache: they fail differently on
purpose — an unavailable cache costs money, an unavailable budget would spend it without limit.

## GatewayProviderErrorRatio

**Means.** More than 20% of one model's provider-bound calls ended in a failure status over two minutes. Cache
hits and policy refusals are excluded from both sides of the ratio because they never reached a provider.

**Check.** The *Failover safety* panel: `RETRYABLE_FAILURE` (pre-send or classified retryable: the gateway retried
and failed over), `UNKNOWN_OUTCOME` (post-send: held, never retried), `FALLBACK_OK` (a fallback answered). A trace
in Jaeger shows each attempt as its own `chat <model>` span, in order. Is the breaker open (GatewayBreakerOpen)?

**Act.** A provider incident: wait, or take the model out of the catalogue route. A contract failure
(`PROVIDER_CONTRACT_FAILURE`) after a provider change: the adapter needs a fix.

**Do not.** Raise the retry count. Add retry to the unknown-outcome path.

## GatewayBreakerOpen

**Means.** The circuit breaker for one model opened (50% failures over the last 20 calls, at least 10 calls) and
holds open for 30s. Calls to that model are not sent; routing fails over to the next model if one is eligible.

**Check.** `resilience4j_circuitbreaker_state` and `resilience4j_circuitbreaker_failure_rate` for the model; the
same incident in GatewayProviderErrorRatio.

**Act.** Usually nothing: the breaker half-opens on its own and closes when calls succeed. If it flaps, treat it as
the provider incident it is.

**Do not.** Force the breaker closed to "let traffic through".

## GatewayCacheDegraded

**Means.** The cache store could not be reached, and calls went straight to the provider. Cache fails **open**:
the call succeeds, at full provider cost. A ticket, because nothing is refused.

**Check.** `gateway_cache_degraded_total` by `task_class`; the cache Redis's health. Ledger rows carry
`cache_tier = DEGRADED`.

**Act.** Restore the cache Redis. Entries are short-lived and encrypted; there is nothing to recover — the cache
refills.

**Do not.** Make the cache fail closed. Point the cache at the budget Redis.

## GatewayTargetDown

**Means.** Prometheus could not scrape a gateway's management port for 15s. The process is down, restarting, or
unreachable. Replicas are discovered by DNS, so a replica that was never started does not count as down.

**Check.** `docker compose ps` (demonstration) or the orchestrator's view; the container's last log lines; whether
the API port answers while the management port does not (a management-port problem, not an outage).

**Act.** Restart the process. On start it reports ready only once the database, providers and the budget store
are reachable.

**Do not.** Expose metrics on the API port to "fix" scraping: the management port is separate on purpose.

## GatewayOutboxLag

**Means.** The oldest outbox event not yet published is older than 30s. Events wait in Postgres while the broker is
unreachable. Nothing is lost: each outbox row commits with its ledger row, and the relay publishes it when the
broker returns (at-least-once with consumer deduplication). Rollups and the cost panel fall behind meanwhile.

**Check.** `gateway_outbox_pending`, `gateway_outbox_oldest_pending_age_seconds`,
`gateway_outbox_relay_events_total` by `outcome` (`failed` means the broker refused or was unreachable). Kafka's
health. `GET /api/v1/admin/outbox/backlog` as an operator.

**Act.** Restore the broker. The relay drains the backlog on its next runs; watch `pending` fall to zero.

**Do not.** Delete unpublished outbox rows: each is the only report of a charged call.

## GatewayOutboxPoisoned

**Means.** An outbox row failed to publish five times or was refused by the event payload policy (a key with no
declared kind). The policy error names the key, never the value. The row stays until a person acts.

**Check.** `GET /api/v1/admin/outbox/poison` as an operator: the row's event type and `last_error`. A policy refusal
means a producer change added a field without a declared kind — a code defect to fix first.

**Act.** Fix the cause, then requeue: `POST /api/v1/admin/outbox/{eventId}/requeue` (single operator, audited as
`OUTBOX_EVENT_REQUEUED`). Consumers deduplicate, so a requeue of an already-delivered event is harmless.

**Do not.** Delete the row: there is deliberately no discard for outbox rows. (`demo/run_faults.sh` deletes the one
row it injected itself, which never reported a call.)

## AggregatorConsumerLag

**Means.** The aggregator is more than 100 records behind the calls topic for a minute. Rollups and the cost panel
are stale; the ledger is not affected.

**Check.** `aggregator_consumer_lag`; `aggregator_environment_retries_total` rising means the aggregator's database
or the DLQ broker is failing and it is retrying without limit (by design: an environment failure dead-letters
nothing). The aggregator's logs.

**Act.** Restore what it depends on. It resumes from its committed offset; offsets are committed only after a
record is handled.

**Do not.** Reset the consumer group's offsets forward to "catch up": the skipped calls would never be counted.

**Known gap.** A stopped aggregator disappears from DNS discovery, so it stops reporting lag rather than reporting a
large one. In the demonstration stack that case shows only as rollups not moving. A deployment would alert on the
missing series (`absent(aggregator_consumer_lag)`) once the aggregator is always expected to run.

## AggregatorDeadLetters

**Means.** At least one event failed on its own merits (unparseable, unsupported schema version, a value the
rollup refuses) and spent its retry budget. It sits on `gateway.calls.v1.dlq` byte for byte, with the reason as a
code in headers; the aggregator's `dead_letter` table holds positions and workflow state, never the payload.

**Check.** `GET /api/v1/admin/dlq` on the aggregator, then `GET /api/v1/admin/dlq/{id}`: reason code, attempts,
source positions.

**Act.** A producer fault: fix it first, then request a replay (`POST /{id}/request-replay` with the ticket id).
Junk: request a discard with a reason code (`POST /{id}/request-discard`). **A second person approves or rejects**
(`/approve`, `/reject`); the same token subject cannot approve its own request (403 `DLQ_SELF_APPROVAL`, and a
CHECK constraint refuses it in the database). After a replay, confirm `aggregator_events_total{outcome="applied"}`
moved and no new dead letter appeared for the same record. See `EVENTS.md` §9.1.

**Do not.** Replay before the cause is fixed. Approve your own request with a second account.

## GatewayEvalDrift

**Means.** The last drift run (`EvalDriftJob`, D1.2.4) re-ran a frozen baseline and a case that passed when the
baseline was frozen now fails, or the score fell by more than the baseline allows. Calls still work; answers changed.

**Check.** `gateway_eval_drift_newly_failing_cases` and `gateway_eval_drift_score_delta_pct` for the `baseline` label.
The job's log line names the newly failing case keys and warns if a case ran on a model other than the baseline's.
The drift calls are ordinary ledger rows under tenant `eval-drift`.

**Act.** Find what changed: the provider model behind the catalogue key, the routing order, or the prompt. Pin or
roll back the model if the change was not intended. If the new behaviour is the accepted one, refresh the baseline
by the documented procedure (`docs/testing/FEATURE_TESTING_GUIDE.md`, T18): a new `vN` file, never an edit.

**Do not.** Raise the thresholds or edit the recorded result in place to silence the alert.

## GatewayEvalDriftStale

**Means.** No drift run has completed for two days. Either the job is disabled, the baseline is unreadable or does
not match its prompt (`gateway_eval_drift_runs_total{outcome="baseline_unreadable"|"baseline_mismatch"}`), or runs
end `incomplete` (provider down, budget refused).

**Act.** Fix the cause shown by the `outcome` label. Drift is not being measured until a run completes.

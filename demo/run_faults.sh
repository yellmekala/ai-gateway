#!/usr/bin/env bash
# Force each alerting scenario against the demonstration stack, check that its alert fires in Prometheus and that
# Alertmanager delivered a mail for it to Mailpit, then put everything back. Exits 0 only if every check passed.
#
#   demo/up.sh telemetry events     # first
#   demo/run_faults.sh              # about ten minutes
#
# No provider key is used: every call goes to the stub, which fails on request ([[stub:fail=...]]).
# Faults are real ones, made with docker: a stopped Redis, a stopped broker, a stopped gateway. Two are injected
# directly because nothing in the API can produce them, and both are cleaned up: an outbox row whose payload breaks
# the event policy, and a record on the calls topic that is not an event.
#
# Evidence is written to docs/evidence/phase10/ (alerts.json, mails.json, faults.log).
set -uo pipefail
cd "$(dirname "$0")/.."

COMPOSE=(docker compose -f deploy/compose.yaml --profile telemetry --profile events)
export GATEWAY_CACHE_KEY=unused-for-start-stop   # interpolation only; running containers keep the key they started with
GW=http://localhost:8080
MGMT=http://localhost:9464
PROM=http://localhost:9090
MAIL=http://localhost:8025
OUT=docs/evidence/phase10
mkdir -p "$OUT"
LOG="$OUT/faults.log"
: > "$LOG"

RUN="$(date +%s)"
TENANT="faults-$RUN"
BUDGET_TENANT="faults-budget-$RUN"
CONSUMER="$(scripts/dev-token.sh "$TENANT")"
BUDGET_CONSUMER="$(scripts/dev-token.sh "$BUDGET_TENANT")"
OPERATOR="$(scripts/dev-token.sh "$TENANT" GATEWAY_OPERATOR faults-operator)"

declare -a PASSED=() FAILED=()
log()  { printf '%s  %s\n' "$(date -u +%H:%M:%S)" "$*" | tee -a "$LOG"; }
pass() { PASSED+=("$1"); log "PASS  $1"; }
fail() { FAILED+=("$1"); log "FAIL  $1"; }

# Leave nothing stopped, whatever happens.
restore() {
  for svc in redis-cache redis-budget kafka gateway aggregator; do
    "${COMPOSE[@]}" start "$svc" >/dev/null 2>&1 || true
  done
}
trap restore EXIT

call() {  # call <token> <content> -> prints the HTTP status
  curl -s -o /dev/null -w '%{http_code}' -X POST "$GW/api/v1/chat" \
    -H "Authorization: Bearer $1" -H 'Content-Type: application/json' \
    -H "Idempotency-Key: faults-$(date +%s%N)-$RANDOM" \
    -d "{\"taskClass\":\"SUMMARY\",\"messages\":[{\"role\":\"USER\",\"content\":\"$2\"}]}"
}

firing() {  # firing <alertname> -> 0 if Prometheus has it firing now
  curl -s "$PROM/api/v1/alerts" | python -c "
import json, sys
alerts = json.load(sys.stdin)['data']['alerts']
sys.exit(0 if any(a['labels']['alertname'] == sys.argv[1] and a['state'] == 'firing' for a in alerts) else 1)" "$1"
}

wait_alert() {  # wait_alert <alertname> <timeout seconds>
  local name="$1" deadline=$(( $(date +%s) + $2 ))
  while (( $(date +%s) < deadline )); do
    if firing "$name"; then pass "alert $name fired"; return 0; fi
    sleep 3
  done
  fail "alert $name did not fire within $2s"
}

readiness() { curl -s -o /dev/null -w '%{http_code}' "$MGMT/actuator/health/readiness"; }

wait_readiness() {  # wait_readiness <timeout>: until the gateway itself reports ready (it reconnects on its own)
  local deadline=$(( $(date +%s) + $1 ))
  while (( $(date +%s) < deadline )); do
    [[ "$(readiness)" == 200 ]] && return 0
    sleep 2
  done
  return 1
}

psql_gw() { MSYS_NO_PATHCONV=1 docker exec ai-gateway-demo-postgres-1 psql -U gateway -d gateway -tAc "$1"; }

# ---- preconditions ---------------------------------------------------------------------------------------------
for url in "$MGMT/actuator/health/readiness" "$PROM/-/ready" "$MAIL/api/v1/info" http://localhost:9093/-/ready; do
  if ! curl -fsS -o /dev/null "$url"; then
    echo "not reachable: $url  (start the stack with: demo/up.sh telemetry events)" >&2
    exit 2
  fi
done
docker inspect ai-gateway-demo-kafka-1 >/dev/null 2>&1 || { echo "the events profile is not running" >&2; exit 2; }
curl -s -X DELETE "$MAIL/api/v1/messages" >/dev/null
log "run $RUN: tenants $TENANT and $BUDGET_TENANT; mailbox cleared"

# ---- 0. baseline -----------------------------------------------------------------------------------------------
codes=""; for i in 1 2 3 4 5; do codes+="$(call "$CONSUMER" "baseline $i") "; done
log "baseline calls: $codes  readiness: $(readiness)"
[[ "$codes" == "200 200 200 200 200 " ]] && pass "baseline calls succeed" || fail "baseline calls: $codes"

# ---- 1. budget denial ------------------------------------------------------------------------------------------
put=$(curl -s -o /dev/null -w '%{http_code}' -X PUT "$GW/api/v1/admin/budgets/$BUDGET_TENANT" \
  -H "Authorization: Bearer $OPERATOR" -H 'Content-Type: application/json' \
  -d '{"tokenLimit":60,"windowSeconds":86400,"enforcement":"HARD_STOP"}')
codes=""; for i in 1 2 3 4 5 6 7 8; do codes+="$(call "$BUDGET_CONSUMER" "budget $i") "; done
log "budget limit set: $put; calls against a 60-token limit: $codes"
[[ "$codes" == *429* ]] && pass "budget exhaustion returns 429" || fail "no 429 in: $codes"
wait_alert GatewayBudgetDenials 60

# ---- 2. provider failures, failover, breaker -------------------------------------------------------------------
codes=""; for i in $(seq 1 12); do codes+="$(call "$CONSUMER" "[[stub:fail=RETRYABLE]] attempt $i") "; done
log "retryable failures (each fails over, then fails): $codes"
codes=""; for i in 1 2 3; do codes+="$(call "$CONSUMER" "after breaker $i") "; done
log "calls while the breaker is open: $codes"
wait_alert GatewayBreakerOpen 60
wait_alert GatewayProviderErrorRatio 120

# ---- 3. unknown outcome ----------------------------------------------------------------------------------------
code=$(call "$CONSUMER" "[[stub:fail=UNKNOWN]] once")
log "post-send timeout: $code (held, not retried)"
[[ "$code" == 504 ]] && pass "unknown outcome returns 504" || fail "unknown outcome returned $code"
wait_alert GatewayUnknownOutcomesHeld 90

# ---- 4. cache store down: fails open ---------------------------------------------------------------------------
"${COMPOSE[@]}" stop redis-cache >/dev/null 2>&1
codes=""; for i in 1 2 3; do codes+="$(call "$CONSUMER" "cache down $i") "; done
log "redis-cache stopped; calls: $codes  readiness: $(readiness)"
[[ "$codes" == "200 200 200 " ]] && pass "cache down: calls still succeed (fails open)" || fail "cache down: $codes"
wait_alert GatewayCacheDegraded 60
"${COMPOSE[@]}" start redis-cache >/dev/null 2>&1
log "redis-cache started"

# ---- 5. budget store down: fails closed ------------------------------------------------------------------------
"${COMPOSE[@]}" stop redis-budget >/dev/null 2>&1
codes=""; for i in 1 2 3; do codes+="$(call "$CONSUMER" "budget store down $i") "; done
ready_down="$(readiness)"
log "redis-budget stopped; calls: $codes  readiness: $ready_down"
[[ "$codes" == "503 503 503 " ]] && pass "budget store down: calls refused (fails closed)" || fail "budget store down: $codes"
[[ "$ready_down" == 503 ]] && pass "readiness reports 503 without the budget store" || fail "readiness was $ready_down"
wait_alert GatewayGovernanceUnavailable 60
wait_alert GatewayBudgetReconcileStale 150
"${COMPOSE[@]}" start redis-budget >/dev/null 2>&1
t0=$(date +%s)
wait_readiness 90 && log "redis-budget started; readiness 200 again after $(( $(date +%s) - t0 ))s (the gateway reconnects on its own)" \
  || fail "readiness did not return after the budget store came back"
code=$(call "$CONSUMER" "budget store back")
[[ "$code" == 200 ]] && pass "budget store back: calls succeed" || fail "budget store back: $code"

# ---- 6. broker down: the outbox holds events -------------------------------------------------------------------
"${COMPOSE[@]}" stop kafka >/dev/null 2>&1
codes=""; for i in 1 2 3; do codes+="$(call "$CONSUMER" "broker down $i") "; done
log "kafka stopped; calls: $codes (the ledger row and the outbox row commit; publishing waits)"
[[ "$codes" == "200 200 200 " ]] && pass "broker down: calls succeed" || fail "broker down: $codes"
wait_alert GatewayOutboxLag 120
"${COMPOSE[@]}" start kafka >/dev/null 2>&1
deadline=$(( $(date +%s) + 120 ))
while (( $(date +%s) < deadline )); do
  pending=$(psql_gw "select count(*) from outbox_event where published_at is null and publish_attempts < 5")
  [[ "$pending" == 0 ]] && break
  sleep 3
done
[[ "$pending" == 0 ]] && pass "broker back: the outbox drained" || fail "outbox still has $pending pending"

# ---- 7. a poisoned outbox row (injected) -----------------------------------------------------------------------
# The payload carries a key the event policy has no kind for. The relay refuses it and the row is poisoned; the
# policy names the key, never the value. There is no discard for outbox rows, so the demo deletes its own row after.
poison_id=$(python -c "import uuid; print(uuid.uuid4())")
psql_gw "insert into outbox_event (id, tenant_id, aggregate_type, aggregate_id, topic, event_type, schema_version,
         payload, created_at) values ('$poison_id', '$TENANT', 'INVOCATION', gen_random_uuid(), 'gateway.calls.v1',
         'invocation.completed', 1, '{\"note\":\"injected by run_faults\"}', now())" >/dev/null
log "injected outbox row $poison_id with a payload key outside the policy"
wait_alert GatewayOutboxPoisoned 90
psql_gw "select left(coalesce(last_error,''), 120) from outbox_event where id = '$poison_id'" | sed 's/^/        last_error: /' | tee -a "$LOG"
psql_gw "delete from outbox_event where id = '$poison_id'" >/dev/null
log "deleted the injected row"

# ---- 8. a record on the calls topic that is not an event (injected) --------------------------------------------
printf 'not-json-%s\n' "$RUN" | MSYS_NO_PATHCONV=1 docker exec -i ai-gateway-demo-kafka-1 \
  /opt/kafka/bin/kafka-console-producer.sh --bootstrap-server localhost:9092 --topic gateway.calls.v1 >/dev/null 2>&1
log "produced one malformed record to gateway.calls.v1"
wait_alert AggregatorDeadLetters 90

# ---- 9. a gateway that cannot be scraped -----------------------------------------------------------------------
"${COMPOSE[@]}" stop gateway >/dev/null 2>&1
log "gateway stopped"
wait_alert GatewayTargetDown 90
"${COMPOSE[@]}" start gateway >/dev/null 2>&1
wait_readiness 180 && log "gateway started; readiness: $(readiness)" || fail "gateway did not become ready"
code=$(call "$CONSUMER" "gateway back")
[[ "$code" == 200 ]] && pass "gateway back: calls succeed" || fail "gateway back: $code"

# ---- mail: one per rule that fired -----------------------------------------------------------------------------
sleep 25   # group_wait 5s, group_interval 15s
curl -s "$PROM/api/v1/alerts" > "$OUT/alerts.json"
curl -s "$MAIL/api/v1/messages?limit=200" > "$OUT/mails.json"
expected=(GatewayBudgetDenials GatewayBreakerOpen GatewayProviderErrorRatio GatewayUnknownOutcomesHeld
          GatewayCacheDegraded GatewayGovernanceUnavailable GatewayBudgetReconcileStale GatewayOutboxLag
          GatewayOutboxPoisoned AggregatorDeadLetters GatewayTargetDown)
for name in "${expected[@]}"; do
  line=$(python -c "
import json, sys
msgs = json.load(open(sys.argv[1]))['messages'] or []
hits = [m for m in msgs if '] ' + sys.argv[2] + ' (' in m['Subject']]
print(len(hits), ' | '.join(sorted({m['Subject'] + ' -> ' + m['To'][0]['Address'] for m in hits})))" "$OUT/mails.json" "$name")
  count="${line%% *}"
  log "mail  $name: $line"
  [[ "$count" -ge 1 ]] && pass "mail for $name" || fail "no mail for $name"
done

# ---- the stack is back -----------------------------------------------------------------------------------------
restore
wait_readiness 120 || true
[[ "$(readiness)" == 200 ]] && pass "readiness 200 after restore" || fail "readiness after restore: $(readiness)"
not_running=$(docker ps -a --filter label=com.docker.compose.project=ai-gateway-demo --filter status=exited \
  --format '{{.Names}}' | grep -v grants || true)
[[ -z "$not_running" ]] && pass "every container is running" || fail "stopped: $not_running"

echo
log "passed ${#PASSED[@]}, failed ${#FAILED[@]}"
for f in "${FAILED[@]:-}"; do [[ -n "$f" ]] && log "  failed: $f"; done
(( ${#FAILED[@]} == 0 ))

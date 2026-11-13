#!/usr/bin/env bash
# Plan 13.3: the measured load test. Runs the Gatling simulation twice against a fresh compose stack on the stub
# provider, once with virtual threads on and once off, and reconciles Gatling's request counts with ledger rows.
#
# Usage: perf/run.sh [on|off|both]    (default both)
#   PERF_USERS (12 per scenario), PERF_RAMP (30 s), PERF_HOLD (60 s), PERF_STUB_DELAY_MS (50)
#
# Local only. Uses the stub provider: no key, no spend. Runs under its own compose project (ai-gateway-perf), so it
# never touches the demo stack, and removes its containers and volumes at the end of each mode.
# Output: docs/evidence/load-test/<mode>/ (Gatling report, ledger counts, environment).
set -euo pipefail
cd "$(dirname "$0")/.."

MODES="${1:-both}"
[[ "$MODES" == both ]] && MODES="on off"
USERS="${PERF_USERS:-12}"
RAMP="${PERF_RAMP:-30}"
HOLD="${PERF_HOLD:-60}"
STUB_DELAY_MS="${PERF_STUB_DELAY_MS:-50}"
TENANTS_PER_SCENARIO=4
SCENARIOS="cache_hit stub_miss budget_block sensitivity_block streaming"
PROJECT=ai-gateway-perf
COMPOSE=(docker compose -p "$PROJECT" -f deploy/compose.yaml -f perf/compose.perf.yaml)
GW=http://localhost:8080
OUT_ROOT=docs/evidence/load-test

jar=gateway-api/target/gateway-api-0.1.0-SNAPSHOT-exec.jar
[[ -f "$jar" ]] || { echo "build first: ./mvnw -B -ntp -DskipTests install" >&2; exit 2; }
scripts/dev-token.sh perf-bootstrap >/dev/null   # creates the local key pair once

psql() { MSYS_NO_PATHCONV=1 "${COMPOSE[@]}" exec -T postgres psql -U gateway -d gateway -v ON_ERROR_STOP=1 "$@"; }

for mode in $MODES; do
  case "$mode" in on) vt=true ;; off) vt=false ;; *) echo "mode is on or off" >&2; exit 2 ;; esac
  out="$OUT_ROOT/virtual-threads-$mode"
  rm -rf "$out"; mkdir -p "$out"
  run="$(date +%s)"
  echo "== virtual threads $mode (run $run)"

  export PERF_VIRTUAL_THREADS="$vt"
  GATEWAY_CACHE_KEY="$(openssl rand -base64 32)"; export GATEWAY_CACHE_KEY
  "${COMPOSE[@]}" down -v --remove-orphans >/dev/null 2>&1 || true
  "${COMPOSE[@]}" up -d --wait --wait-timeout 300 postgres redis-budget redis-cache gateway

  # Tenants: four per scenario, named for the scenario so the ledger can be split by it afterwards.
  tokens="$(pwd)/perf/target/tokens-$mode.csv"; mkdir -p perf/target; : > "$tokens"
  operator="$(scripts/dev-token.sh "perf-$run-ops" GATEWAY_OPERATOR perf-operator)"
  for s in $SCENARIOS; do
    for i in $(seq 1 $TENANTS_PER_SCENARIO); do
      tenant="perf-$run-${s//_/-}-$i"
      printf '%s,%s,%s\n' "$s" "$tenant" "$(scripts/dev-token.sh "$tenant")" >> "$tokens"
      if [[ "$s" == budget_block ]]; then
        code=$(curl -s -o /dev/null -w '%{http_code}' -X PUT "$GW/api/v1/admin/budgets/$tenant" \
          -H "Authorization: Bearer $operator" -H 'Content-Type: application/json' \
          -d '{"tokenLimit":1,"windowSeconds":86400,"enforcement":"HARD_STOP"}')
        [[ "$code" == 200 || "$code" == 204 ]] || { echo "budget PUT for $tenant returned $code" >&2; exit 1; }
      fi
    done
  done

  # Environment, recorded before the run.
  {
    echo "mode: virtual threads $mode (SPRING_THREADS_VIRTUAL_ENABLED=$vt)"
    echo "run id: $run"
    echo "started: $(date -u +%Y-%m-%dT%H:%M:%SZ)"
    echo "users per scenario: $USERS (each a keep-alive connection looping for ramp + hold; ramp ${RAMP}s, hold ${HOLD}s at full concurrency); 5 scenarios; $TENANTS_PER_SCENARIO tenants each"
    echo "stub delay: ${STUB_DELAY_MS} ms per non-streamed call; stream: 10 chunks, 5 ms apart"
    echo "host cpu: $(powershell -NoProfile -Command '(Get-CimInstance Win32_Processor).Name' 2>/dev/null | tr -d '\r')"
    echo "host logical processors: $(nproc); host memory GB: $(powershell -NoProfile -Command '[math]::Round((Get-CimInstance Win32_ComputerSystem).TotalPhysicalMemory/1GB,1)' 2>/dev/null | tr -d '\r')"
    echo "docker: $(docker info --format '{{.ServerVersion}} {{.OperatingSystem}}, {{.NCPU}} cpus, {{.MemTotal}} bytes')"
    echo "gateway jvm: $("${COMPOSE[@]}" exec -T gateway java -version 2>&1 | head -1 | tr -d '\r')"
    echo "load generator jvm: $(java -version 2>&1 | head -1 | tr -d '\r')"
    for svc in gateway postgres redis-budget redis-cache; do
      img="$("${COMPOSE[@]}" images "$svc" --format json 2>/dev/null | sed -n 's/.*"Repository":"\([^"]*\)".*"Tag":"\([^"]*\)".*/\1:\2/p' | head -1)"
      echo "image $svc: $img $(docker image inspect "$img" --format '{{index .RepoDigests 0}}' 2>/dev/null)"
    done
    echo "gateway jar sha256: $(sha256sum "$jar" | cut -d' ' -f1)"
    echo "git head: $(git rev-parse --short HEAD) (working tree $(git status --porcelain | wc -l | tr -d ' ') changed paths)"
  } > "$out/environment.txt"

  t0="$(psql -tAc "select now()")"
  ./mvnw -B -ntp -q -f perf/pom.xml -Pperf gatling:test \
    -Dperf.tokens="$tokens" -Dperf.label="virtual-threads-$mode" -Dperf.users="$USERS" \
    -Dperf.rampSeconds="$RAMP" -Dperf.holdSeconds="$HOLD" -Dperf.stubDelayMs="$STUB_DELAY_MS" \
    | tee "$out/gatling-console.txt"
  sleep 3   # let the last ledger writes commit
  t1="$(psql -tAc "select now()")"

  # Ledger: rows for this run's tenants in the run window, by scenario and status.
  psql -c "
    select regexp_replace(tenant_id, '^perf-$run-(.*)-[0-9]+\$', '\\1') as scenario, status, count(*) as ledger_rows
      from invocation_ledger
     where tenant_id like 'perf-$run-%' and created_at between '$t0' and '$t1'
     group by 1, 2 order by 1, 2;" > "$out/ledger-counts.txt"
  echo "window: $t0 .. $t1" >> "$out/ledger-counts.txt"

  report="$(ls -dt perf/target/gatling/gatewayloadsimulation-* | head -1)"
  cp -r "$report" "$out/gatling-report"

  "${COMPOSE[@]}" down -v --remove-orphans >/dev/null 2>&1
  echo "== done: $out"
done

#!/usr/bin/env bash
# Start the demonstration stack (deploy/compose.yaml). No provider key is used: the gateway routes to the stub.
#
#   demo/up.sh                         postgres, two redis, the gateway
#   demo/up.sh telemetry               + collector, Jaeger, Prometheus, Alertmanager, Mailpit, Grafana
#   demo/up.sh telemetry events        + Kafka and the aggregator (the outbox drains; Grafana's cost panel fills)
#   demo/up.sh telemetry events console scaleout
#   BUILD=1 demo/up.sh ...             rebuild the two jars first (tests skipped; run mvn verify for the tests)
#
# Stop with demo/down.sh.
set -euo pipefail
cd "$(dirname "$0")/.."

profiles=()
for p in "$@"; do
  case "$p" in
    telemetry|events|console|scaleout) profiles+=(--profile "$p") ;;
    *) echo "unknown profile: $p (telemetry, events, console, scaleout)" >&2; exit 2 ;;
  esac
done
ARGS=("$@")
has() { local want="$1" a; for a in "${ARGS[@]:-}"; do [[ "$a" == "$want" ]] && return 0; done; return 1; }

gateway_jar=gateway-api/target/gateway-api-0.1.0-SNAPSHOT-exec.jar
aggregator_jar=usage-aggregator/target/usage-aggregator-0.1.0-SNAPSHOT-exec.jar
if [[ "${BUILD:-0}" == "1" || ! -f "$gateway_jar" || ! -f "$aggregator_jar" ]]; then
  ./mvnw -B -ntp -q -DskipTests package
fi

# The dev key pair is generated once into private/dev-jwt (git-ignored) by the token script.
scripts/dev-token.sh demo >/dev/null

# One cache key for every replica. A throwaway value for a local cache of stub answers.
GATEWAY_CACHE_KEY="$(openssl rand -base64 32)"
export GATEWAY_CACHE_KEY

if has telemetry; then
  export MANAGEMENT_OTLP_TRACING_ENDPOINT=http://otel-collector:4318/v1/traces
  mkdir -p docs/evidence/phase10/collector
fi
if has events; then
  export GATEWAY_OUTBOX_RELAY_ENABLED=true
  export GATEWAY_KAFKA_BOOTSTRAP_SERVERS=kafka:9092
fi
if has console && [[ ! -f gateway-console/dist/index.html ]]; then
  (cd gateway-console && npm ci && npm run build)
fi

docker compose -f deploy/compose.yaml "${profiles[@]}" up -d --wait --wait-timeout 300
# Grafana's cost panel reads the rollup through a read-only role; the grant needs the aggregator's schema to exist.
if has events; then
  docker compose -f deploy/compose.yaml "${profiles[@]}" --profile grants run --rm --no-deps grafana-grants
fi

echo
echo "gateway        http://localhost:8080   (metrics and probes on :9464)"
has telemetry && echo "grafana        http://localhost:3000   prometheus http://localhost:9090   alertmanager http://localhost:9093"
has telemetry && echo "jaeger         http://localhost:16686  mailpit    http://localhost:8025"
has console   && echo "console        http://localhost:5173"
has scaleout  && echo "balancer       http://localhost:8088   (three replicas; X-Upstream names the one that answered)"
exit 0

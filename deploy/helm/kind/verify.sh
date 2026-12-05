#!/usr/bin/env bash
# Plan 13.4: verify the reference chart on a local kind cluster.
#
#   1. pods become ready (startup, liveness and readiness probes on the management port);
#   2. one governed stub call through a port-forward writes exactly one ledger row;
#   3. a rolling restart under a steady stream of calls drops no completed call: every 200 the client saw has its
#      ledger row, and no call failed to connect;
#   4. the NetworkPolicy refuses a caller without the client label.
#
# Usage: deploy/helm/kind/verify.sh [--keep]     (--keep leaves the cluster up for inspection)
# Needs: docker, kind, helm, kubectl (PATH or private/tools), the gateway jar built. Local only: the stub provider,
# no key. The cluster has its own kubeconfig under private/kind/, so the caller's current kubectl context is untouched.
# Evidence: docs/evidence/phase13/kind/
set -euo pipefail
cd "$(dirname "$0")/../../.."

KEEP="${1:-}"
CLUSTER=ai-gateway-p134
NS=ai-gateway
DEPS=ai-gateway-deps
RELEASE=gw
SVC="$RELEASE-ai-gateway"
OUT=docs/evidence/phase13/kind
tool() { local t="$1"; if command -v "$t" >/dev/null 2>&1; then command -v "$t"; else echo "private/tools/$t/$t.exe"; fi; }
KIND="$(tool kind)"; HELM="$(tool helm)"; KUBECTL="$(command -v kubectl)"
mkdir -p private/kind "$OUT"
# A Windows path for the native kubectl and helm (MSYS_NO_PATHCONV below stops the automatic conversion).
KUBECONFIG="$(pwd)/private/kind/kubeconfig"; command -v cygpath >/dev/null && KUBECONFIG="$(cygpath -w "$KUBECONFIG")"; export KUBECONFIG
k() { MSYS_NO_PATHCONV=1 "$KUBECTL" "$@"; }
log() { echo "[$(date +%H:%M:%S)] $*" | tee -a "$OUT/verify.log"; }
psql_q() { k -n "$DEPS" exec deploy/postgres -- psql -U gateway -d gateway -tAc "$1" | tr -d '\r'; }
: > "$OUT/verify.log"

jar=gateway-api/target/gateway-api-0.1.0-SNAPSHOT-exec.jar
[[ -f "$jar" ]] || { echo "build first: ./mvnw -B -ntp -DskipTests install" >&2; exit 2; }

log "tools: $("$KIND" version) | helm $("$HELM" version --short) | $("$KUBECTL" version --client 2>/dev/null | head -1)"
log "building image ai-gateway:local from gateway-api/Dockerfile"
docker build -q -f gateway-api/Dockerfile -t ai-gateway:local . >/dev/null
log "image: $(docker image inspect ai-gateway:local --format '{{.Id}}')"

if ! "$KIND" get clusters 2>/dev/null | grep -qx "$CLUSTER"; then
  log "creating kind cluster $CLUSTER"
  "$KIND" create cluster --config deploy/helm/kind/cluster.yaml --kubeconfig "$KUBECONFIG" --wait 120s
fi
log "node: $(k get nodes -o jsonpath='{.items[0].status.nodeInfo.kubeletVersion} {.items[0].status.nodeInfo.osImage}')"
for img in ai-gateway:local pgvector/pgvector:pg17 redis:7-alpine curlimages/curl:8.17.0; do
  docker image inspect "$img" >/dev/null 2>&1 || docker pull -q "$img" >/dev/null
  # A single-platform archive: Docker Desktop's containerd image store makes `kind load docker-image` fail on
  # multi-platform indexes ("content digest ... not found").
  docker save --platform linux/amd64 -o private/kind/image.tar "$img"
  "$KIND" load image-archive private/kind/image.tar --name "$CLUSTER" >/dev/null
done
rm -f private/kind/image.tar

# Stand-ins for the external dependencies, with a throwaway password shared through two Secrets.
db_password="$(openssl rand -hex 16)"
k create namespace "$DEPS" --dry-run=client -o yaml | k apply -f - >/dev/null
k -n "$DEPS" create secret generic postgres --from-literal=password="$db_password" --dry-run=client -o yaml | k apply -f - >/dev/null
k apply -f deploy/helm/kind/deps.yaml >/dev/null
k -n "$DEPS" rollout status deploy/postgres deploy/redis-budget deploy/redis-cache --timeout=180s >/dev/null
log "dependencies ready in $DEPS"

scripts/dev-token.sh kind-bootstrap >/dev/null   # creates the local key pair once
k create namespace "$NS" --dry-run=client -o yaml | k apply -f - >/dev/null
k -n "$NS" create secret generic ai-gateway-db --from-literal=password="$db_password" --dry-run=client -o yaml | k apply -f - >/dev/null
k -n "$NS" create secret generic ai-gateway-cache --from-literal=key="$(openssl rand -base64 32)" --dry-run=client -o yaml | k apply -f - >/dev/null
k -n "$NS" create configmap ai-gateway-jwt --from-file=public.pem=private/dev-jwt/public.pem --dry-run=client -o yaml | k apply -f - >/dev/null

log "helm upgrade --install $RELEASE"
t0=$(date +%s)
"$HELM" upgrade --install "$RELEASE" deploy/helm/ai-gateway -n "$NS" -f deploy/helm/kind/values-kind.yaml --wait --timeout 8m >/dev/null
log "1. release ready after $(( $(date +%s) - t0 ))s"
k -n "$NS" get pods -o wide | tee "$OUT/pods.txt" >/dev/null
k -n "$NS" get deploy,svc,pdb,networkpolicy,sa -o wide > "$OUT/resources.txt"
ready=$(k -n "$NS" get deploy "$SVC" -o jsonpath='{.status.readyReplicas}')
log "   ready replicas: $ready/2; securityContext: $(k -n "$NS" get deploy "$SVC" -o jsonpath='{.spec.template.spec.containers[0].securityContext}')"
[[ "$ready" == 2 ]] || { log "FAIL: not ready"; exit 1; }

# 2. One governed call through a port-forward.
run="$(date +%s)"
tenant="kind-pf-$run"
token="$(scripts/dev-token.sh "$tenant")"
k -n "$NS" port-forward "svc/$SVC" 18080:8080 >/dev/null 2>&1 &
pf=$!
trap 'kill $pf 2>/dev/null || true' EXIT
for _ in $(seq 1 30); do curl -s -o /dev/null http://127.0.0.1:18080/ && break; sleep 1; done
reply=$(curl -s -w '\nHTTP %{http_code}' -X POST http://127.0.0.1:18080/api/v1/chat \
  -H "Authorization: Bearer $token" -H "Idempotency-Key: kind-pf-$run" -H 'Content-Type: application/json' \
  -d '{"taskClass":"SUMMARY","messages":[{"role":"USER","content":"summarise the settlement cycle"}]}')
kill $pf 2>/dev/null || true
echo "$reply" > "$OUT/port-forward-call.txt"
rows=$(psql_q "select count(*) from invocation_ledger where tenant_id = '$tenant'")
psql_q "select status, model_key, data_sensitivity, execution_certainty from invocation_ledger where tenant_id = '$tenant'" >> "$OUT/port-forward-call.txt"
log "2. port-forward call: $(echo "$reply" | tail -1); ledger rows for $tenant: $rows"
[[ "$rows" == 1 && "$reply" == *"HTTP 200"* ]] || { log "FAIL: expected one row and a 200"; exit 1; }

# 3. Rolling restart under load, from a client pod the NetworkPolicy admits.
rtenant="kind-roll-$run"
rtoken="$(scripts/dev-token.sh "$rtenant")"
k -n "$NS" delete pod rollout-client --ignore-not-found >/dev/null
k -n "$NS" run rollout-client --image=curlimages/curl:8.17.0 --image-pull-policy=Never --restart=Never \
  --labels=ai-gateway-client=true --env="TOKEN=$rtoken" --env="RUN=$run" --command -- sh -c '
    i=0
    while [ ! -f /tmp/stop ]; do
      i=$((i+1))
      code=$(curl -s -o /dev/null -w "%{http_code}" --max-time 60 -X POST "http://'"$SVC"':8080/api/v1/chat" \
        -H "Authorization: Bearer $TOKEN" -H "Idempotency-Key: roll-$RUN-$i" -H "Content-Type: application/json" \
        -d "{\"taskClass\":\"SUMMARY\",\"messages\":[{\"role\":\"USER\",\"content\":\"[[stub:delay=300]] rollout call $i\"}]}")
      echo "call $i $code"
      sleep 0.1
    done
    echo "done $i"; sleep 3600' >/dev/null
k -n "$NS" wait --for=condition=Ready pod/rollout-client --timeout=60s >/dev/null
sleep 10
log "3. rolling restart under load (client sends one call at a time, each held 300 ms by the stub)"
t0=$(date +%s)
k -n "$NS" rollout restart "deploy/$SVC" >/dev/null
k -n "$NS" rollout status "deploy/$SVC" --timeout=8m >/dev/null
log "   rollout complete after $(( $(date +%s) - t0 ))s"
sleep 10
k -n "$NS" exec rollout-client -- touch /tmp/stop
sleep 5
k -n "$NS" logs rollout-client > "$OUT/rollout-client.txt"
sent=$(grep -c '^call ' "$OUT/rollout-client.txt")
ok=$(grep -c '^call [0-9]* 200$' "$OUT/rollout-client.txt" || true)
other=$(grep '^call ' "$OUT/rollout-client.txt" | grep -vc ' 200$' || true)
ledger_ok=$(psql_q "select count(*) from invocation_ledger where tenant_id = '$rtenant' and status = 'OK'")
ledger_all=$(psql_q "select count(*) from invocation_ledger where tenant_id = '$rtenant'")
{
  echo "calls sent: $sent; 200: $ok; anything else: $other"
  echo "ledger rows for $rtenant: $ledger_all (OK: $ledger_ok)"
  psql_q "select status, count(*) from invocation_ledger where tenant_id = '$rtenant' group by 1"
  k -n "$NS" get pods -o wide
} > "$OUT/rollout-summary.txt"
log "   calls sent $sent, 200 $ok, other $other; ledger rows $ledger_all (OK $ledger_ok)"
[[ "$other" == 0 && "$ok" == "$ledger_ok" && "$ledger_all" == "$sent" ]] || { log "FAIL: a completed call was dropped or a call failed"; exit 1; }

# 4. NetworkPolicy: a pod without the client label cannot reach the API port.
k -n "$NS" delete pod outsider --ignore-not-found >/dev/null
code=$(k -n "$NS" run outsider --image=curlimages/curl:8.17.0 --image-pull-policy=Never --restart=Never --rm -i --quiet \
  --command -- sh -c "curl -s -o /dev/null -w '%{http_code}' --max-time 5 http://$SVC:8080/actuator/health || true" 2>/dev/null | tr -d '\r')
log "4. caller without the client label: HTTP '${code:-none}' (000 = no connection)"
[[ "$code" == 000 || -z "$code" ]] || { log "FAIL: NetworkPolicy did not refuse the outsider"; exit 1; }

k -n "$NS" delete pod rollout-client --ignore-not-found >/dev/null
log "PASS: all four checks"
if [[ "$KEEP" != --keep ]]; then
  "$KIND" delete cluster --name "$CLUSTER" --kubeconfig "$KUBECONFIG" >/dev/null
  log "cluster $CLUSTER deleted"
fi

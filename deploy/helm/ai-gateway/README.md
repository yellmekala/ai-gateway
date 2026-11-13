# ai-gateway Helm chart

**Reference manifests, verified on kind.** Not a claim of availability: nothing here was run on a managed cluster, and one cluster node cannot show node-failure behaviour.

The chart deploys the gateway only. Postgres (pgvector), the two Redis instances (budget, cache) and Kafka (optional) are external; their hosts are values, and the egress NetworkPolicy allows exactly those destinations.

| Object | What it states |
|---|---|
| Deployment | non-root (65532), read-only root filesystem plus a `/tmp` emptyDir, all capabilities dropped, seccomp `RuntimeDefault`, requests and limits, rolling update with `maxUnavailable: 0` |
| Probes | startup and liveness on `/actuator/health/liveness`, readiness on `/actuator/health/readiness`, all on the management port (the gateway's separate probes) |
| Shutdown | `preStop` sleep 10 s (kubelet sleep action, 1.30+) so endpoint removal propagates, then Spring graceful shutdown for up to 95 s (a non-stream call can take 90 s, a stream at most 75 s), `terminationGracePeriodSeconds` 115 |
| HPA | CPU utilisation, 2 to 6 replicas, 5-minute scale-down window |
| PDB | `minAvailable: 1` |
| NetworkPolicy | ingress to the API port only from pods labelled `ai-gateway-client=true` (and the management port from `metricsFrom`); egress to DNS, Postgres, Redis, Kafka (when on) and the provider CIDRs. The chart refuses to render with an egress target unset |
| Secrets | `secretKeyRef` only: database password, cache encryption key, provider key. No value is in the chart |

## Verify

```
helm lint deploy/helm/ai-gateway -f deploy/helm/ci-values.yaml --strict
helm template gw deploy/helm/ai-gateway -f deploy/helm/ci-values.yaml | kubeconform -strict -summary -kubernetes-version 1.33.0 -
./mvnw -B -ntp -DskipTests install && deploy/helm/kind/verify.sh     # kind: ready, one ledger row, rolling restart, NetworkPolicy
```

CI runs the first two. The kind run is local (it needs Docker and about 3 GB): its output is `docs/evidence/phase13/kind/`.

## Limits stated

- NetworkPolicy matches addresses, not names. The provider allow-list in the application (`gateway.egress.allowed-hosts`) is by host name; the chart needs the provider's CIDRs for the network layer, or an egress proxy. Both layers must agree.
- The per-replica rate limit multiplies with the replica count (ADR-21 describes the shared option, not built).
- The HPA scales on CPU only, and kind has no metrics-server, so the HPA object is validated by `kubeconform` but not exercised on kind.
- Image is the distroless image from `gateway-api/Dockerfile`, loaded into kind by name. Publishing and signing are out of scope here (11.2 builds it, `image.yml` in CI).

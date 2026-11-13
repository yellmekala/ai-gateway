# Load test (plan 13.3): measured on the stub provider

Every figure below is from the runs in `docs/evidence/load-test/` (raw Gatling reports, console output, ledger counts, environment files), produced by `perf/run.sh`.
There is **no cost figure**: the stub provider has no price. These numbers describe this laptop, this build and this configuration, once each; they are not a capacity claim.

## What was run

Gatling 3.16.0 (Java DSL), `perf/` (a standalone Maven project, not a module of the gateway build and not a deployable), against the compose stack (`deploy/compose.yaml`, no profile: Postgres, two Redis, one gateway on the stub provider), under its own compose project. The load generator ran on the same machine as the stack.

| Scenario | What a request is | Expected answer |
|---|---|---|
| `cache_hit` | the same question every time (4 tenants, after one miss each) | 200, `CACHE_HIT_EXACT` |
| `stub_miss` | a different question each time, stub held 50 ms | 200, `OK` |
| `budget_block` | a tenant whose budget is 1 token, already spent | 429 before cache and provider |
| `sensitivity_block` | a synthetic card number with no model cleared for RESTRICTED in the routing list | 422 `SENSITIVITY_BLOCKED` |
| `streaming` | stream of 10 chunks, 5 ms apart | 200 with a `completed` event |

Load shape: each scenario has 12 virtual users, each one keep-alive connection sending requests back to back (no think time). Users arrive evenly over a 30 s ramp, and each loops for 90 s, so all 60 connections (5 scenarios x 12) are active together for 60 s, with the first users finishing as the last ones arrive. Each scenario has its own 4 tenants, so ledger rows are counted per scenario. Every request has a fresh idempotency key.

Settings that differ from the defaults, all in `perf/compose.perf.yaml`, each so that a scenario measures its own path and not a limit: per-tenant rate limit and default budget raised, routing list `stub-echo,stub-echo-b` (no model cleared for RESTRICTED), trace sampling 0. The two runs differ in one variable, `SPRING_THREADS_VIRTUAL_ENABLED`.

## Environment

| | |
|---|---|
| Host | 11th Gen Intel Core i5-1135G7 (4 cores, 8 logical), 23.7 GB RAM, Windows 11 |
| Docker | 29.8.0 Docker Desktop, 6 CPUs and 9.7 GiB available to containers; no CPU or memory limit set on the gateway container |
| Gateway JVM | OpenJDK 21.0.13 (image `eclipse-temurin:21-jre`, digest `sha256:0b99b3376fbb50dbf9c0af8535fdd5b8eb0d3fdfc8b1e4967f383b6919f6901a`) |
| Gateway jar | `gateway-api-0.1.0-SNAPSHOT-exec.jar`, sha256 `253a81f753c50430850723cbcafdfc9f4c72784ca1b5eb338d808be4538c6da9`, built from `69b9f21` plus uncommitted Phase 13 work (59 changed paths) |
| Postgres | `pgvector/pgvector@sha256:ccc6e83d6e35e931dc7c5def2022729d5a6c370318d099181995567ff1fb4d6b` |
| Redis (2) | `redis@sha256:520775a41a63e77e06c73e35d2fd9cc15921a609516818796b4ecbb813078bc7` |
| Load generator | Gatling 3.16.0 on Java 21.0.5, same host |

Per-run files: `docs/evidence/load-test/virtual-threads-{on,off}/environment.txt`.

## Results

Response times in milliseconds, as Gatling reports them (client side, including the loopback hop through Docker Desktop). "req/s" is the average over the whole run including ramp.


### Virtual threads on

| Scenario | Requests | OK | KO | % KO | req/s | min | p50 | p95 | p99 | max (ms) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| All Requests | 36003 | 36003 | 0 | 0 | 305.11 | 8 | 106 | 430 | 626 | 1269 |
| cache_hit | 10105 | 10105 | 0 | 0 | 85.64 | 8 | 83 | 278 | 417 | 1009 |
| stub_miss | 3465 | 3465 | 0 | 0 | 29.36 | 70 | 287 | 611 | 791 | 1269 |
| budget_block | 7589 | 7589 | 0 | 0 | 64.31 | 12 | 119 | 346 | 485 | 878 |
| sensitivity_block | 11551 | 11551 | 0 | 0 | 97.89 | 9 | 70 | 249 | 376 | 803 |
| streaming | 3293 | 3293 | 0 | 0 | 27.91 | 70 | 306 | 630 | 812 | 1195 |

| Scenario | Gatling requests | Ledger rows (expected status) | Ledger rows (other) | Equal |
|---|---:|---:|---:|:---:|
| cache_hit | 10105 | 10105 | 0 | yes |
| stub_miss | 3465 | 3465 | 0 | yes |
| budget_block | 7589 | 7589 | 0 | yes |
| sensitivity_block | 11551 | 11551 | 0 | yes |
| streaming | 3293 | 3293 | 0 | yes |
| **all** | 36003 | | | yes (ledger 36003) |

### Virtual threads off

| Scenario | Requests | OK | KO | % KO | req/s | min | p50 | p95 | p99 | max (ms) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| All Requests | 32826 | 32826 | 0 | 0 | 278.19 | 8 | 142 | 375 | 489 | 1229 |
| cache_hit | 9489 | 9489 | 0 | 0 | 80.42 | 8 | 106 | 235 | 305 | 1198 |
| stub_miss | 3693 | 3693 | 0 | 0 | 31.3 | 68 | 289 | 486 | 582 | 1198 |
| budget_block | 6883 | 6883 | 0 | 0 | 58.33 | 12 | 151 | 311 | 402 | 1013 |
| sensitivity_block | 9031 | 9031 | 0 | 0 | 76.53 | 8 | 112 | 247 | 317 | 648 |
| streaming | 3730 | 3730 | 0 | 0 | 31.61 | 71 | 284 | 468 | 563 | 1229 |

| Scenario | Gatling requests | Ledger rows (expected status) | Ledger rows (other) | Equal |
|---|---:|---:|---:|:---:|
| cache_hit | 9489 | 9489 | 0 | yes |
| stub_miss | 3693 | 3693 | 0 | yes |
| budget_block | 6883 | 6883 | 0 | yes |
| sensitivity_block | 9031 | 9031 | 0 | yes |
| streaming | 3730 | 3730 | 0 | yes |
| **all** | 32826 | | | yes (ledger 32826) |

## Reconciliation

For each run, the number of requests Gatling sent equals the number of ledger rows written for that run's tenants in the run window, per scenario (tables above). Rows were counted by `status`: every `cache_hit` row is `CACHE_HIT_EXACT` apart from the first answer per tenant (`OK`, 4 per run), and the other scenarios wrote only their expected status. No request was lost between the client and the ledger, and no request wrote two rows.

## Reading the figures

- **Virtual threads on or off.** In these two single runs, virtual threads gave higher total throughput (305 against 278 requests per second) and higher tail latency (p99 626 ms against 489 ms), and a lower median (106 ms against 142 ms). Each configuration was run once, on a machine that is also running the load generator, with 60 concurrent connections and a stub that answers in 50 ms. The difference in tail latency is plausibly noise or CPU contention on the shared host; this test does not show that one setting is better, and it does not answer the MVC-versus-WebFlux question beyond "MVC with either setting handled this load with no failures". A repeat of each configuration, on a separate load-generator host, would be needed before claiming a difference.
- **Not a saturation test.** Nothing failed, so the load stayed below what this build can handle on this machine. The gateway container had no CPU limit and the generator shared the CPUs.
- **Streaming figures** are the time to the last byte of a 10-chunk stream at 5 ms per chunk, not time to first token (13.1 measures that on the server).
- **Cache hits are not free of the database.** A cache hit still writes its ledger row, which is why `cache_hit` is not an order of magnitude faster than the blocked scenarios.

## Findings while building the test

1. **A load generator can look like a gateway failure.** The first complete run opened a new connection per request; 100% of its failures were `Connection refused` from Docker Desktop's loopback proxy, and none reached the gateway (the ledger rows equalled the successes). The test now reuses connections. Those figures are not published.
2. **Random UUIDs in prompts are sometimes read as card numbers** (BUGS #50, 13.2): a long all-digit stretch of a UUID passes Luhn about one time in ten, so 12 of roughly 4,000 plain requests in that run were refused as RESTRICTED. The test now uses letters-only tokens in prompts and keeps the UUID in the idempotency key.

## Reproduce

```
./mvnw -B -ntp -DskipTests install      # builds the gateway jar
perf/run.sh                              # both modes, about 7 minutes; or: perf/run.sh on | off
python3 -I perf/summarize.py docs/evidence/load-test
```

`perf/run.sh` removes its own containers and volumes at the end of each mode. CI only compiles the simulation (`perf-compile`): a shared runner's numbers would mean nothing.

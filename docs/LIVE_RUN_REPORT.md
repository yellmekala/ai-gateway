# Live Run Report — Phase 3.8

**Run:** 2026-11-09, one run of `LiveRunIT` against the real provider. **Model:** `openai-gpt-4o-mini`,
pricing version `openai-list-2024-07`, region `global`.

**Provenance.** Every figure below was read back from this run's `invocation_ledger` rows, not from
HTTP responses or the provider dashboard. The prices are the seeded list price (configuration, see
`SCHEMA_DESIGN.md` §7), so the USD figures are what this gateway *attributes*, not an invoice. One
run of six calls is a sample, not a benchmark: the latency figures describe this run from one
network location and say nothing about percentiles.

## Method

- Six fixed questions (arithmetic, fact, sentiment classification, extraction, short summary,
  ledger arithmetic) sent through `POST /api/v1/chat`. The full gateway ran: JWT, idempotency,
  routing, classification-driven executor, ledger and outbox.
- `temperature = 0`, `maxOutputTokens = 40`.
- Each answer checked with a deterministic property assertion (an expected substring), then hand
  scored. Answer text was written only to `target/live-run/` (git-ignored) and is not in this file.
- Opt-in only: tagged `openai`, excluded from the default build, and skipped without `OPENAI_API_KEY`.

## Ledger figures

| # | task class | status | input | output | cached | estimated USD | actual USD | gateway ms | provider ms |
|---|---|---|---|---|---|---|---|---|---|
| q1 | REASONING | OK | 22 | 1 | 0 | 0.00002730 | 0.00000390 | 2954 | 2350 |
| q2 | SUMMARY | OK | 20 | 2 | 0 | 0.00002700 | 0.00000420 | 2353 | 2342 |
| q3 | CLASSIFICATION | OK | 40 | 2 | 0 | 0.00003000 | 0.00000720 | 1040 | 1022 |
| q4 | EXTRACTION | OK | 36 | 1 | 0 | 0.00002940 | 0.00000600 | 1218 | 1204 |
| q5 | SUMMARY | OK | 22 | 12 | 0 | 0.00002730 | 0.00001050 | 1268 | 1244 |
| q6 | REASONING | OK | 38 | 1 | 0 | 0.00002970 | 0.00000630 | 2562 | 2554 |

| Total | Value |
|---|---|
| Calls / ledger rows | 6 / 6, all `OK`, all `PROVIDER_REPORTED`, all `EXECUTED` |
| Tokens | 178 input, 19 output, 0 cached |
| Estimated cost (pre-call) | 0.00017070 USD |
| Actual cost (attributed) | 0.00003810 USD |
| Gateway latency, min / median / max | 1040 / 2353 / 2954 ms |
| Provider latency, min / median / max | 1022 / 2342 / 2554 ms |
| Gateway overhead (gateway − provider) | 8 to 24 ms on calls 2–6; the first call carried 604 ms of warm-up |

## Scores

| # | Property assertion | Hand score |
|---|---|---|
| q1 | pass | correct |
| q2 | pass | correct |
| q3 | pass | correct |
| q4 | pass | correct |
| q5 | **fail** | correct: a valid definition that did not use the expected word "match" |
| q6 | pass | correct |

Property assertions: 5/6. Hand score: 6/6 (reviewed by the engineer running the run).

## What this run shows, and what it does not

- **Shows:** the real adapter, cost engine and ledger agree end to end. Usage is provider-reported,
  the pricing version is on every row, and each actual cost equals
  `(input × 0.00015 + output × 0.0006) / 1000` at scale 8.
- **Shows:** the pre-call estimate is conservative by design, about 4.5 × the actual cost here,
  because it reserves for the full `maxOutputTokens`, while the answers used 1 to 12 tokens. That is
  the intended direction: Phase 4 reserves budget from the estimate, so a tenant is briefly
  under-served rather than over-spent.
- **Shows:** q5 is why a substring property is a floor, not a judge. A correct paraphrase failed it.
  Deterministic property assertions catch regressions cheaply; they do not grade answers.
- **Does not show:** latency percentiles, throughput, behaviour under load, or a real post-send
  timeout. That last one is proven against a local fake in `UnknownOutcomeIT`, where the timing can be
  forced.

## Reproduce

```bash
set -a && . ./.env && set +a      # loads OPENAI_API_KEY into this shell only; never echo it
./mvnw -B -ntp -pl gateway-api -am install -DskipTests
./mvnw -B -ntp -pl gateway-api verify -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false \
       -Dit.test=LiveRunIT -Dit.excludedGroups=none
cat gateway-api/target/live-run/live-run-report.md
```

Cost of this run at the seeded price: under a hundredth of a cent.

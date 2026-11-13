# Bugs found and fixed

Every defect found while building and demonstrating Phases 0–12, in one place. The full wording stays where it was first
recorded: each phase's "Defects found and fixed" in `PHASE_TRACKER.md`, and "Defects found while writing this guide" in
`FEATURE_TESTING_GUIDE.md`. This file is the index. Add a row at the end of every phase.

**Found by:** *test* is a new automated test failing first · *demo* is the manual run for the feature testing guide ·
*CI* is GitHub Actions only, never locally · *review* is re-reading the guide against the system.
**Kind:** *code* is a gateway bug · *test* is a wrong or weak test · *setup* is environment or tooling · *doc* is a stale or
wrong statement.

| # | Phase | Kind | Symptom | Cause | Fix | Pinned by | Found by |
|---|---|---|---|---|---|---|---|
| 1 | 3 | code | The packaged jar did not start | A `test`-scoped `spring-boot-starter` in `gateway-api/pom.xml` demoted the starter (and snakeyaml) out of the runtime classpath; the tests ran on the test classpath and passed | Removed the declaration | starting the built jar in the guide's setup | demo |
| 2 | 4 | code | Readiness reported healthy with a breaker forced open | `ModelGuards.accepting()` treated `FORCED_OPEN` as accepting | Forced-open counts as not accepting | `ConcurrencyIsolationIT` | test |
| 3 | 4 | test | A test property silently kept its default | Two `@DynamicPropertySource` methods registering the same property do not compose | Base class registers env-style names; `application-it.yml` supplies defaults | the IT suite | test |
| 4 | 4 | code | A semantic-cache lookup could run without `hnsw.iterative_scan` | Outside a transaction the setting was not guaranteed to be in effect for the query | Set and read back per lookup; refuse to run without it | `SemanticCacheIT` | test |
| 5 | 5 | code | `0000000000000` masked as a card number | An all-zero digit run passes Luhn | Single-digit runs rejected | `PatternDetectorTest` | test (false-positive corpus) |
| 6 | 5 | test | `PayloadLeakageIT` failed with exactly three log lines | Asserted "more than three" captured lines | Asserts the three known lines | `PayloadLeakageIT` | test |
| 7 | 6 | test | The pathological-regex test proved nothing | `(a+)+$` is optimised by the JDK and never hit the read budget | A probed pattern that does exceed it | `AssertionEvaluatorTest` | test |
| 8 | 6 | test | `EvalRunnerIT` expected 2 ledger rows, got 6 | The prompt did not pin temperature 0, so the policy rightly ran 3 repeats | Tests pin temperature 0 where one run is meant | `EvalRunnerIT` | test |
| 9 | 6 | doc | The guide named `prompt_version` and showed a promotion Phase 6 refuses | Stale after Phase 6 | Corrected; Phases 1–5 re-checked by script (52 of 52) | `private/scratch/verify_guide.sh` | review |
| 10 | 7 | code | A silent provider stream was never timed out | The idle watchdog was armed only after the first line | Armed as soon as the response starts | `OpenAiStreamingIT.idleWatchdog` | test |
| 11 | 7 | code | The `routed` event was designed and never sent | Missing in the runner | Sent first; a failed write there ends as `NOT_SENT` | `StreamingIT` (2 cases) | test |
| 12 | 7 | test | `DisconnectSettlementIT` assumed 500 tokens per stream | Streams carry 300 + 5 input | Asserts the exact ledger sum (6 × 305) | `DisconnectSettlementIT` | test |
| 13 | 7 | test | `CancellationTest.stubbornProviderIsInterrupted` red on CI only | Read the interrupt flag before the interrupted thread ran its `catch` | Runner waits up to 500 ms for the thread; the test waits for the flag | `CancellationTest` | CI (run #6) |
| 14 | 7 | test | `CancellationTest.containerReportedDisconnectIsNoticed` red on CI only | Disconnected on a 150 ms timer before any chunk existed | Disconnects after 5 chunks | `CancellationTest` | CI (run #7) |
| 15 | 7 | setup | The first disconnect demos did not disconnect | A buffered `curl \| tr \| head` pipe let the stream finish | `curl --max-time` | the guide's §7 captures | demo |
| 16 | 8 | code | Kafka producer refused its configuration | `delivery.timeout.ms` smaller than linger + request timeout | Values corrected | `OutboxRelayIT.brokerOutageDefersWithoutPoisoning` | test |
| 17 | 8 | code | A bad `granularity` returned 404 | A `@RequestParam` type mismatch was mapped like a malformed id | 400 `INVALID_PARAMETER` for query parameters | `UsageRollupIT.rangeValidated` | test |
| 18 | 8 | test | `UsageRollupIT.tenantFromTheTokenOnly` asserted the wrong code | The existing filter already answers 400 `TENANT_OVERRIDE_REJECTED` | Test corrected | `UsageRollupIT` | test |
| 19 | 8 | code | The aggregator did not compile | Missing validation starter; `EventParser` caught too narrow an exception | Both fixed | `EventParserTest` | test (first compile) |
| 20 | 8 | test | `AggregatorOutageIT` compared a JSON number to a string | Wrong assertion | Fixed | `AggregatorOutageIT` | test |
| 21 | 8 | setup | `gateway.calls.v1` created with 1 partition and no retention | The aggregator started first and the broker auto-created the topic | Broker runs with auto-create off; the producer owns topics (`EVENTS.md` §2) | demo script | demo |
| 22 | 8 | setup | A "stop" that did not stop; two aggregators in one group | `taskkill //PID` rejected by the shell | `Stop-Process -Id`; environment rebuilt, run repeated | — | demo |
| 23 | 8 | setup | Kafka CLI tools could not reach the broker from inside the container | They used the advertised host address | An internal listener on 19092 | demo script | demo |
| 24 | 9 | code | A quick reconnect got `429 FEED_LIMIT` | A closed tab held its feed slot until the next 15 s heartbeat; a servlet notices a gone client only on a write | At the cap, probe the tenant's connections twice 50 ms apart and drop dead ones | `ConsoleReconnectIT.closedFeedsReleaseTheCap` (failed before, passes after) | demo (screenshot run) |
| 25 | 9 | code | A normal feed disconnect logged at ERROR with a stack trace | `AsyncRequestNotUsableException` reached the catch-all handler | Dedicated handler, DEBUG | log inspection | demo |
| 26 | 9 | code | Console: "Registered v1" vanished | The list reload ran through the wrapper that clears notices | Separate fetch paths | golden-path test 1 | test |
| 27 | 9 | code | Console: the feed stayed down after a server close or a 429 | No retry | Retries after `Retry-After`, or 1 s after a close; 401/403 final | golden-path test 4 | demo |
| 28 | 9 | test | e2e prompt call got 400 | The test sent `settings`; settings come from the prompt version (the gateway was right) | Test corrected | golden-path test 2 | test |
| 29 | 9 | code | One rollup bucket drew as a full-width bar | Bar width not capped | Capped | screenshot `03-usage.png` | demo |
| 30 | 10 | code | A seven-character `Idempotency-Key` returned 500 `INTERNAL_ERROR` | The class-level `@Validated` chat controller throws `ConstraintViolationException`, which no handler mapped | Mapped to 400 `INVALID_REQUEST`; the rejected value is not echoed | `ChatEndpointIT.idempotencyKeyLengthIsAClientError` | demo |
| 31 | 10 | setup | Every Prometheus target "down" with 401 | No `metrics_path`: Prometheus asked for `/metrics`, which the security chain refuses | `metrics_path: /actuator/prometheus` on every job | `promtool check config` in CI; targets `up` in the demo | demo |
| 32 | 10 | setup | Replica and aggregator targets "down" when their profile was not started, which would page for containers nobody ran | Static targets | DNS discovery: a service that is not running resolves to nothing and is absent | the target list in the demo | demo |
| 33 | 10 | setup | `demo/up.sh` exited 1 with every service healthy | `up --wait` treats the one-shot grant container's exit 0 as a failure | The grant moved to its own `grants` profile, run with `compose run --rm` after `up` | `demo/up.sh` exits 0 | demo |
| 34 | 10 | code | `GatewayBudgetDenials` never fired for the first denials | The gateway creates a counter series on first use, so it is born at its value with no zero before it; Prometheus 3 does not extrapolate `increase()` to zero, so the increase was 0 | Recording rules count a series that did not exist 2m ago at its whole value (`unless … offset 2m`), else `increase()`; used for budget denials, governance unavailable, cache degraded, dead letters | the "born" series in `gateway.rules.test.yml` | demo |
| 35 | 10 | test | `LogFormatTest.plainTextOnRequest` passed alone and failed in the full build | Spring Boot does not reconfigure Logback while another open context has it marked initialised, and the test context cache keeps contexts open in the surefire JVM, so the test inherited ECS | `LoggingSystem.cleanUp()` before each start in the test (production runs one application per JVM) | `LogFormatTest` in the full build | test |
| 36 | 10 | code | A promtool run failed once: an alert's summary showed 1 where 2 was expected | The recording rules were in their own group, and groups are evaluated independently, so an alert could read the previous evaluation's value | Each recording rule moved to the top of the group that reads it (rules in a group run in order) | `gateway.rules.test.yml`, five consecutive passing runs | test |
| 37 | 11 | test | Full build: `too many clients already` in `CaptureStartupIT`, `ConcurrencyIsolationIT`, `PrometheusEndpointIT`; `OutboxTransactionalIT` failed once | Phase 11 added Spring contexts (export, Bedrock); every cached context keeps a pool of up to 10 on one shared test Postgres with the default 100 connections | The test container starts with `max_connections=400`; `gateway-api` rerun 80 + 159 green | the full build itself | *test* (full build) |
| 38 | 11 | code | Bedrock calls retried by themselves, so one logical call could be sent twice | The AWS SDK retries by default; ADR-15 says only classified failures retry | `AwsRetryStrategy.doNotRetry()`; the executor decides | `BedrockContractIT` (one request seen per failed call) | *test* |
| 39 | 11 | setup | An unwanted `apache5-client` on the runtime classpath | Transitive dependency of the SDK | Excluded with Netty and Apache; URL-connection client only | build | *test* |
| 40 | 11 | code | Bedrock 408 `ModelTimeoutException` could be read as not sent | It arrives after the request was accepted | Translated to after-send: unknown outcome, never retried | `BedrockContractIT` | *test* |
| 41 | 12 | code | A runaway agent ended `FAILED` instead of `STOPPED (STEPS)` | LangChain4j's `maxSequentialToolsInvocations` (5) fired before the agent's own guardrails | Set above the step limit so our guard decides | `GuardrailIT.stepLimit` | *test* |
| 42 | 12 | code | A run submitted its agent loop to the same bounded pool as the run: could deadlock | Nested submit to a pool of 2 | The loop runs on its own virtual-thread executor | `GuardrailIT` | review |
| 43 | 12 | code | The app started with an empty `OPENAI_API_KEY` | `@ConditionalOnProperty` matches an empty value | `@ConditionalOnExpression` on a non-blank key; start fails on the missing bean | `GuardrailIT.noRealModel` | *test* |
| 44 | 11 | test | Golden path got 422 on the second call | It reused an idempotency key with a different body, which the gateway correctly refuses | The test now asserts `IDEMPOTENCY_KEY_REUSED` | `GoldenPathIT` | *demo* |
| 45 | 13 | code | A stream whose client had gone could report a first token: a stub chunk arriving after the end counted | `onChunk` stamped the time before asking the lifecycle whether the stream was still open | Only a chunk accepted by the open lifecycle counts | `StreamTimingIT.disconnectBeforeFirstTokenRecordsDurationOnly` | 13.1 test |
| 46 | 13 | code | Every stream ended up to one heartbeat (5 s by default) after the provider finished | The writer waited in `poll(heartbeat)`; `producerDone` did not wake it. Tests use a 200 ms heartbeat | `producerDone` enqueues a wake-up marker the writer never delivers | `BackpressureTest.producerDoneWakesTheWaitingWriter`; capture 6242 ms before, 1251 ms after | 13.1 capture against the jar |
| 47 | 13 | code | A client leaving a stream logged `Unhandled java.io.IOException` at ERROR with a stack trace | Tomcat raises a plain `IOException` on the socket write; only the Spring wrapper type was handled | `IOException` handled as a gone client, type at debug | the capture log has no ERROR lines | 13.1 capture |
| 48 | 13 | test | `ConcurrencyIsolationIT.openCircuitIsPerModel` failed after `stub-private` joined the routing list: with both public circuits open it expected 503 on readiness and got 200 | The test assumed two models. Readiness means at least one model can take a call (ADR-14), and the private model still can | The test now states it: ready while the private model is up, 503 only when it is open too; the private breaker is closed in `@AfterEach` | the same test | full `gateway-api` run |
| 49 | 13 | design | A RESTRICTED call whose only cleared model failed before sending would, on the old failover rule, have had one candidate fewer and been reported as a plain `NOT_SENT`, hiding that a sensitivity rule caused the refusal | Failover candidates are filtered silently | `failoverNarrowedBySensitivity`: if an uncleared model passed every other test, the row is `SENSITIVITY_BLOCKED` (reservation released). Applies to non-stream calls only | `RestrictedNeverReachesPublicModelIT.privateModelDownIsARefusalNotAFailover` | review of the ADR-20 failure paths |
| 50 | 13 | design | In the first load-test run, 12 of 4,000 plain requests were refused `SENSITIVITY_BLOCKED` | The load test put a random UUID in each prompt. The card pattern accepts 13–19 digits with hyphens or spaces between, so a UUID with a long all-digit stretch passes Luhn about 1 time in 10 and is treated as a card. Under 13.2 that is now a refusal, not only a masked value | Not changed in the detector (a looser pattern would miss real cards): the load test uses letters-only tokens, and the UUID stays in the idempotency key. Listed under known limits | The first run's ledger: `SENSITIVITY_BLOCKED` rows in scenarios with no card | 13.3 first run |
| 51 | 14 | test | `JudgeScoringIT` failed with a null case: it read the judge's cases by position | Datasets come back in case-key order, not insertion order | The test looks cases up by key | `JudgeScoringIT.judgedRunIsStoredApartFromTheRun` | first run |
| 52 | 14 | test | The same IT expected ledger status `SUCCESS` for a judge call | The success status is `OK` (`InvocationStatus`) | Corrected the expectation | `JudgeScoringIT` | first run |
| 53 | 14 | test | The release-blocking refusal test expected `422 PROMOTION_EVAL_FAILED` | Promotion refuses a failing run with `409 PROMOTION_EVAL_NOT_PERMITTED` (Phase 6) | Corrected the expectation, to the code `EvalGateIT` already pins | `JudgeScoringIT.highJudgeScoreDoesNotClearAFailingRun` | reading `EvalGateIT` |
| 54 | 14 | docs | The first end-to-end capture labelled the advisory score "50" | Arithmetic in the label, not in the code: (80 + 0) / 2 = 40; the response said 40 | Label fixed, capture re-run | `docs/evidence/phase14/judge-e2e.txt` | reading the capture |
| 55 | 14 | tooling | A `GATEWAY_CALIB_RUN` flag meant to re-render a calibration from its idempotency keys gave 8 `JUDGE_UNPARSEABLE` | An idempotent replay has no `output`: the gateway never stores text (Phase 1 rule), so a replay cannot be scored | Flag removed before commit; the report now prints per-case hand and judge scores (integers only) so a run needs no re-render. The re-run that followed was served by the exact cache at $0 | `JudgeCalibrationTest` (per-case lines); ledger: 8 `IDEMPOTENT_REPLAY`, 16 `CACHE_HIT_EXACT`, 8 `OK` | live calibration |

Known and not fixed:
- Phase 14.1: judge calls are ordinary message calls, so an identical (input, answer) pair can be answered from the exact
  cache (a `CACHE_HIT` row, zero cost) on a later run. The verdict is the same one; the record's cost then reads zero.
- Phase 14.1: a judge call that fails after sending (unknown outcome) has its own ledger row, but the judge record adds
  zero for it. The ledger row is the cost source; the record's `judge_cost_usd` is a convenience sum.
- Phase 14.1: `GatewayChatJudge` (calibration) reports cost as zero; the calibration report names the ledger key prefix
  where the real cost is.
- Phase 14.1: the judge has been calibrated once, on 8 synthetic items (`docs/evidence/phase14/judge-calibration-live.txt`): a usability check on this rubric, not a quality figure. Judge calls with identical prompts at temperature 0 are served by the exact cache, so a repeat calibration on the same gateway measures the cache, not the model, unless the cache is purged first.
- Phase 14.2: no embedding model has been measured; the harness figures in `docs/evidence/phase14/` are from stand-ins.
- Phase 13.2: a digit run in free text that passes Luhn is treated as a card number whatever it is (a UUID, an order number). With sensitivity routing that means such a request is RESTRICTED and goes only to a cleared model, or is refused. Callers should keep identifiers that are long digit strings out of prompts. BUGS #50.
- Phase 13: `PayloadLeakageIT.nothingLeaks` failed twice in full builds (a "4111" in a `security_audit` row) and passed alone and on a rerun. It searches the JSON of random UUIDs and microsecond timestamps; a chance match is plausible but not proven. The failure message now names the matching row. `ConcurrencyIsolationIT.overflowFailsOver` and `OpenAiStreamingIT.idleWatchdog` also failed once each under load and passed alone (wall-clock assertions).
- Phase 11: the S3 export's server-side encryption is requested and asserted from the request; `s3mock` does not encrypt, so encryption at rest is not observed.
- Phase 11: the Bedrock fixtures were written from the documentation, not recorded; a live call may differ.
- Phase 8: stopping the aggregator's consumer interrupts its thread, so the Kafka client logs `Failed to close coordinator`
  at ERROR on shutdown. Cosmetic.
- Phase 9: money is sent as a JSON number, so the browser parses it as a float. It is shown exactly up to 15 significant digits.
  Changing it to a string would change an API in use since Phase 3 (`FEATURE_TESTING_GUIDE.md` §9.3).

## Lessons that changed how the work is done

1. **Test the artifact you ship.** The jar that would not start passed every test (#1). The guide now starts the packaged jar.
2. **Trigger concurrency tests on observed progress, not a clock,** and run them CPU-limited before pushing (#13, #14).
3. **A demo has to demonstrate.** Two disconnect demos recorded `OK` because the pipe buffered (#15). Check the evidence shows
   the failure you meant to cause.
4. **Re-check the guide against the system**, by script, when a phase changes earlier behaviour (#9).
5. **The fast path finds what the slow path hides.** The feed-cap bug (#24) appeared only when a client reconnected faster
   than a heartbeat. The screenshot run did that by accident; a test now does it on purpose.
6. **Stop processes by PID, never by name** (#22, and the Phase 6 disclosure in `PHASE_TRACKER.md`).
7. **An alert is tested by firing it.** Every rule passed its promtool test; one still never fired against the real gateway,
   because the test series started at zero and real ones do not (#34). The tests now start series the way the gateway does.
8. **A shared test database has a connection budget.** Each cached Spring context keeps a pool; adding contexts can break unrelated tests (#37). Raise the limit or share contexts, and read the first failure, not the last.
9. **A library's own cap can pre-empt yours** (#41). Check which limit fires first and that the one you report is yours.

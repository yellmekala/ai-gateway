# Git guide

How this repository is committed, tagged and checked. The commands are for the owner to run: AI assistants working
here prepare the change and stop before `git commit` (see `CLAUDE.md`).

## Conventions

| | |
|---|---|
| Branch | `main`. CI runs on every push to `main` and every pull request into it. |
| One commit per phase | Title `Phase N: <what was built, comma-separated>`. A follow-up fix in the same phase gets its own commit with the same prefix, for example `Phase 7: wait for the interrupted provider thread`. |
| One tag per phase | `phase1` … `phase8` exist. A phase is tagged only after its CI run is green. |
| Trailers | None. No co-author or "generated with" lines. |
| Never committed | `private/` (dev JWT keys, scratch scripts, logs, notes), `.env` and `.env.local` (provider keys), `*.log`, `target/`, `application-local.yml`; in the console, `node_modules/`, `dist/`, `test-results/`, `playwright-report/`, `.env*`. |
| Evidence | Screenshots and exported files go in `docs/evidence/phaseN/` and are committed. They contain synthetic data only. |

## Before every commit

```bash
# 1. The full build with no keys (unit tests, Testcontainers ITs, ArchUnit rules)
./mvnw -B -ntp clean install

# 2. Optional, before pushing concurrency changes: a CPU-limited run, as CI has fewer cores (Phase 7 lesson).
#    JAVA_TOOL_OPTIONS reaches the forked test JVMs; MAVEN_OPTS would not.
JAVA_TOOL_OPTIONS="-XX:ActiveProcessorCount=2" ./mvnw -B -ntp verify -pl gateway-api -am

# 3. The console (if it changed)
cd gateway-console && npm ci && npm run typecheck && npm test && npm run build && cd ..

# 4. Nothing private is staged
git status --short | grep -E '(^|/)(private/|\.env)' && echo "STOP: private file staged"

# 5. No banned claim crept into prose (CLAUDE.md, "Documentation honesty"); review every hit by hand
grep -rn -i -E "exactly-once|\bDLP\b|high availability|prevents prompt injection|evaluates quality" \
  --include='*.md' --include='*.java' --include='*.ts*' . | grep -v node_modules
```

Step 5 also matches the tables that name the banned phrases in order to forbid them. Those hits are expected.

## Committing Phase 10

Phase 9 is committed (`48a8084`). For Phase 10:

```bash
demo/down.sh                     # stop the demonstration stack first (it writes docs/evidence/phase10/collector/)
git status                       # expect: modified api, adapters, aggregator, core and docs files; new deploy/, demo/,
                                 # telemetry/ code and tests, docs/RUNBOOK.md, docs/evidence/phase10/
git add -A
git status --short | grep -E '(^|/)(private/|\.env)'     # must print nothing
git commit -m "Phase 10: bounded metrics, traces, ECS logs, dashboards, alert rules with owners, fault demo"
git push origin main
# wait for the CI run (jobs verify, eval, console, telemetry) to go green, then:
git tag phase10
git push origin phase10
```

Before committing, run the telemetry checks the CI job runs (Docker needed, no keys):

```bash
docker run --rm --entrypoint promtool -v "$PWD/deploy/prometheus:/p" -w /p/rules prom/prometheus:v3.5.0 test rules gateway.rules.test.yml
GATEWAY_CACHE_KEY=ci-placeholder docker compose -f deploy/compose.yaml --profile telemetry --profile events --profile console --profile scaleout --profile grants config --quiet
```

On Git Bash for Windows, prefix the `docker run` with `MSYS_NO_PATHCONV=1` and use `"$(cygpath -w "$PWD")"`.
Never run `docker compose config` without `--quiet` while a real key is in the environment: it prints the resolved values.

## CI jobs (`.github/workflows/ci.yml`)

| Job | Runs | Needs |
|---|---|---|
| `verify` | `./mvnw -B -ntp verify`: every module, unit tests and Testcontainers ITs | Docker on the runner, no keys |
| `eval` | `./mvnw -B -ntp -pl gateway-eval -am test`: datasets and their pinned checksums | nothing |
| `console` | `npm ci`, `npm run typecheck`, `npm test` (Vitest), `npm run build` | Node 24 |
| `telemetry` | `promtool check config` and `promtool test rules` (every alert rule fires in one case, stays quiet in another), `amtool check-config`, `docker compose config --quiet` over every profile, dashboard JSON parses | Docker, no keys; no stack is started |

Key-gated tests (`OpenAiUsageMetadataIT`, `LiveRunIT`) are skipped or excluded in CI. The Playwright golden path is local
only, because it needs a running gateway (`FEATURE_TESTING_GUIDE.md` §9.8).

**Reading a red run.** Open the failed job, then the failing test's report under the run's artifacts or log. A test that
passes locally and fails only on CI has usually depended on timing. Make it wait on observed progress, not on a clock,
and re-run it locally with `JAVA_TOOL_OPTIONS=-XX:ActiveProcessorCount=2` (`BUGS.md`, Phase 7).

## Fixing things after the fact

```bash
# a follow-up fix for the phase that is not tagged yet: a new commit, same prefix
git commit -m "Phase 9: <what the fix does>"

# the last commit is not pushed yet and needs a change
git add <files> && git commit --amend --no-edit

# a tag was placed on the wrong commit and is NOT pushed yet
git tag -d phase9 && git tag phase9 <commit>

# a pushed tag is wrong: prefer a new commit and leave the tag; moving a published tag rewrites history for others
```

Never force-push `main`. Never commit a key. If a key is ever committed, revoke it at the provider first, then clean the
history. Revoking matters more than the cleanup.

## Useful reads

```bash
git log --oneline --decorate -15          # commits with their tags
git show --stat phase8                    # what a phase changed
git diff phase8 -- docs/                  # doc changes since the last tag
git tag -l 'phase*'                       # phase tags
```

## Committing Phase 11

Phase 10 is committed (`bad2dbd`). Phase 11 is built offline; nothing was applied to AWS.

```bash
demo/down.sh                     # stop the demonstration stack first
git status                       # expect: new infra/, examples/, bedrock and export code, V9 migration, image and infra workflows,
                                 # docs/evidence/phase11/; modified pom.xml, ci.yml, prometheus.yml, docs
git add -A
git status --short | grep -E '(^|/)(private/|\.env|\.terraform/|.*\.tfstate|.*\.auto\.tfvars)'   # must print nothing
git commit -m "Phase 11: Bedrock adapter, ledger export, container images, Terraform plan, consumer example"
git push origin main
# CI jobs: verify, eval, console, telemetry, terraform, sibling-consumer, image build. Green, then:
git tag phase11
git push origin phase11
```

`terraform apply` is **not** part of this commit and was never run. The `ops-agent` repository (`D:\Dev\ops-agent`) has its own
`git init` and no commits: `git add -A && git commit -m "ops-agent: webhook, read-only tools, guardrails, triage email"` there.

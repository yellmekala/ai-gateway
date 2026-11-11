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

## Committing Phase 9

```bash
git status                       # expect: modified docs, api and adapters files; new gateway-console/, docs/evidence/phase9/, feed/ and ledger tests
git add -A
git status --short | grep -E '(^|/)(private/|\.env)'     # must print nothing
git commit -m "Phase 9: console, ledger explorer, live feed, golden path"
git push origin main
# wait for the CI run (jobs verify, eval, console) to go green, then:
git tag phase9
git push origin phase9
```

## CI jobs (`.github/workflows/ci.yml`)

| Job | Runs | Needs |
|---|---|---|
| `verify` | `./mvnw -B -ntp verify`: every module, unit tests and Testcontainers ITs | Docker on the runner, no keys |
| `eval` | `./mvnw -B -ntp -pl gateway-eval -am test`: datasets and their pinned checksums | nothing |
| `console` | `npm ci`, `npm run typecheck`, `npm test` (Vitest), `npm run build` | Node 24 |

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

# Dependency Rationale

Verified versions, the date they were verified, and why each choice was made.
A version table with no verification date is decoration.

---

## Baseline decision — recorded 2026-09-20

**Chosen baseline: Spring Boot 3.5.16 + Spring AI 1.1.8.**

This baseline is past open-source end of life. That is a deliberate,
documented choice, not an oversight, and it is recorded here so that neither a
reviewer nor a future maintainer has to guess.

### The facts as verified

| Fact | Detail | Verified |
|---|---|---|
| Spring Boot 3.5 OSS EOL | 2026-06-30 | 2026-09-20 |
| Final Spring Boot 3.5 OSS release | 3.5.16, shipped 2026-06-25 | 2026-09-20 |
| Final Spring AI 1.1 OSS release | 1.1.8, shipped 2026-06-12 | 2026-09-20 |
| Spring AI 1.1.8's own Boot baseline | 3.5.15 | 2026-09-20 |
| Current supported alternative | Spring Boot 4.x + Spring AI 2.x (requires Spring Framework 7, Jackson 3) | 2026-09-20 |

### Why this baseline anyway

The fifteen design documents, all seventeen ADRs, the ledger contract and the
module boundaries were written against the 3.5 / 1.1 API surface. Rebuilding
the design against Boot 4 before writing any code would have delayed the first
governed call without changing a single architectural claim.

### The cost being accepted

- No further OSS security patches will be published for this line.
  Newly disclosed CVEs against Spring Boot 3.5 or Spring AI 1.1 will not be
  fixed upstream.
- The 1.1 line demonstrably took real CVEs while supported — 1.1.7 carried a
  fix for CVE-2026-41863 and 1.1.8 for CVE-2026-47835. That patch path is now
  closed.
- Any production claim made on this baseline would be dishonest. None is made.

### Why the cost is bounded

ADR-13 and ADR-17 put every governance decision in `gateway-core`, which
compiles with no Spring on the classpath. The framework upgrade surface is
therefore confined to `gateway-adapters` and `gateway-api`. That is not a
convenient claim — it is checkable, and the ArchUnit rule that checks it lands
in Phase 1.

### Migration path (not yet executed)

1. `gateway-core` should require no change. If it does, an ADR-17 violation
   has been present and the ArchUnit rule missed it.
2. `gateway-adapters`: Jackson 2 to Jackson 3, Spring AI advisor interface
   re-verification, starter coordinate changes from Boot 4's modularisation.
3. `gateway-api`: Spring Framework 7 baseline, Spring Security 7, removal of
   any Boot 3 deprecations.
4. Re-run the full Phase 0 verification checklist against the new versions.
   The checklist exists precisely so this is a repeatable exercise.

Trigger for executing the migration: a disclosed CVE against this baseline
with no available mitigation, or the project moving beyond portfolio scope.

### Boot 3.5.16 vs Spring AI 1.1.8's declared 3.5.15

Spring AI 1.1.8 was built against Boot 3.5.15; this project pins 3.5.16, one
patch later on the same line. Taken deliberately to get the final OSS patch
set. To be confirmed in the Phase 0 spike — if any incompatibility appears,
drop to 3.5.15 and record it here.

---

## Build structure

| Choice | Reason |
|---|---|
| BOM import, not `spring-boot-starter-parent` inheritance | Parent inheritance applies Spring defaults to every module including `gateway-core`. Importing the BOM manages versions without adding anything to a module that did not ask for it. Directly serves ADR-17. |
| Plugin versions pinned explicitly | No Boot parent to supply them. Unpinned plugin versions make builds non-reproducible. |
| `maven-enforcer-plugin` on Java `[21,22)` | Fails the build on a wrong JDK rather than producing confusing downstream errors. |
| Maven `[3.9.0,)` floor | Wrapper pins the exact version; the floor catches a stray system Maven. |
| Flyway version not pinned | Boot-managed. Pinning a Boot-managed artifact causes subtle incompatibilities on upgrade. |

---

## To verify in the Phase 0 spike

These are assumed, not confirmed. Nothing in the design may depend on them
until they are checked, and each resolves to a dated row above.

| Item | Status |
|---|---|
| `CallAdvisor` interface shape compiles as written | `[TO-VERIFY]` |
| Streaming advisor interface shape | `[TO-VERIFY]` |
| Both providers return usage metadata | `[TO-VERIFY]` — **stop condition** |
| `SELECT … FOR UPDATE` correct under concurrency | `[TO-VERIFY]` — **stop condition** |
| pgvector image starts under Testcontainers | `[TO-VERIFY]` |
| `SET LOCAL hnsw.ef_search` works | `[TO-VERIFY]` |
| Redis Lua executes; behaviour under mid-script connection loss | `[TO-VERIFY]` |
| Resilience4j aspect order, asserted by a test | `[TO-VERIFY]` |
| JTokkit encodings exist for the initial catalogue | `[TO-VERIFY]` |
| Singleton Testcontainers suite completes without stalling the IDE | `[TO-VERIFY]` |

Versions for ArchUnit, jqwik, JTokkit and Resilience4j are not pinned yet.
They arrive with the increment that first needs them, each verified against
Maven Central at that moment rather than assumed now.

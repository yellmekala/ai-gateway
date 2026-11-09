# HNSW Sweep and Semantic Cache Threshold

**Status.** Measured once, on 2026-11-09, on a development laptop that was running other programs.
Recall figures are reproducible; latency figures are indicative. Nothing here is a production claim:
see "What this does not show" before quoting a number.

## Summary

Three results. The third matters most.

1. **Index parameters.** On 10,000 real embeddings of 1,536 dimensions, recall on the queries a cache
   could actually answer reached 0.99 or better at an `ef_search` of 10 once the index was built with
   `ef_construction = 200`, against 40 to 80 at `ef_construction = 64`. `m` made no visible difference
   between 8 and 32 at this size. **Chosen: `m = 16`, `ef_construction = 200`, `ef_search = 40`**, which gave
   recall 0.998 at a p50 of 2.52 ms and a p95 of 4.05 ms on this machine.
2. **The tenant filter.** The cache query always filters by tenant, and with that filter iterative scan is
   not optional. Without it a query returned 4.2 of 10 rows at 10% selectivity and 0.6 of 10 at 1%
   (`ef_search` 40). With `hnsw.iterative_scan = strict_order` every query returned all 10 and found the
   nearest neighbour for 99.4 to 100% of eligible queries, at about the same latency.
3. **Similarity is not identity, measured.** For requests that differ only in an identifier, an amount or a
   month, the nearest stored request was a different question for 489 of 500 queries. At no threshold from
   0.80 to 0.99 were more than 2.2% of hits the same question. The same question in different words scored
   lower (median 0.852) than the same wording about a different entity (median 0.968). So the semantic
   cache is never consulted for registry prompts, whatever a tenant configured, and a tenant should enable
   it only for free-text questions that carry no identifiers (ADR-5, ADR-15).

## 1. Method

**Corpus.** 10,000 distinct requests rendered from 19 templates with random slot values: account numbers,
merchants, banks, desks, dates, amounts. **The corpus is synthetic**: no production traffic exists in this
repository, and every name is invented. What is real is the embedding. The texts were embedded by
`text-embedding-3-small` at 1,536 dimensions: 10,500 texts, 182,984 prompt tokens as reported by the
provider, which at the list price of 0.00002 USD per 1,000 tokens (configuration, not a measurement) is
about 0.0037 USD. The geometry is that of real text from this kind of source; the distribution of
repetition and novelty is not that of any real deployment.

**Queries.** 500: 250 paraphrases (the same question, other wording, the same slot values) and 250 fresh
questions (new random slot values). None equals a stored request, because an exact repeat is the exact
cache's job.

**Ground truth.** Postgres itself, by sequential scan with no index: `ORDER BY embedding <=> q LIMIT 10`.
Recall is computed by distance, not by id, so equidistant vectors cannot count as misses.

**Metrics.**
- *recall@1* over all queries, and *recall@1 eligible*: over the queries whose exact nearest neighbour has
  cosine similarity of at least 0.90, the only ones a cache with that threshold could answer. Missing a
  neighbour for any other query costs nothing, so this column is the complement of the cache's false-miss rate.
- *recall@10*, to compare with published figures. The cache asks for one row.
- *p50 and p95 latency* of the `LIMIT 1` query the cache issues, through JDBC on one connection, one query
  at a time, including sending the 1,536-float literal as text. Planned with the bound values.
  Best of 3 passes of 500 queries after 50 warm-up queries.

**Environment.** PostgreSQL 16.15 with pgvector 0.8.6 in Docker on the same machine as the client; 8 logical
cores as seen by the JVM, Windows 11, Java 21.0.5. **System CPU load while measuring: mean 68%, maximum
100%**, because an IDE and a browser were running. Treat latency as indicative, and read p50 before p95.

**Tenants** are interleaved uniformly (`tenant_id = i mod 10`, `grp = (i / 10) mod 10`), the worst case:
every neighbourhood is shared by every tenant.

## 2. Index parameters, unfiltered

| m | ef_construction | build s | index MB | ef_search | recall@1 | recall@1 eligible | recall@10 | p50 ms | p95 ms |
|---|---|---|---|---|---|---|---|---|---|
| 8 | 64 | 5.0 | 81.9 | 5 | 0.940 | 0.944 | 0.478 | 2.48 | 4.69 |
| 8 | 64 | 5.0 | 81.9 | 10 | 0.966 | 0.969 | 0.958 | 2.39 | 3.63 |
| 8 | 64 | 5.0 | 81.9 | 20 | 0.984 | 0.986 | 0.982 | 2.87 | 7.85 |
| 8 | 64 | 5.0 | 81.9 | 40 | 0.990 | 0.992 | 0.991 | 2.69 | 5.18 |
| 8 | 64 | 5.0 | 81.9 | 80 | 0.996 | 0.996 | 0.996 | 3.07 | 8.02 |
| 8 | 64 | 5.0 | 81.9 | 160 | 0.996 | 0.996 | 0.996 | 3.34 | 7.01 |
| 8 | 64 | 5.0 | 81.9 | 320 | 0.998 | 0.998 | 0.997 | 3.87 | 6.26 |
| 16 | 64 | 7.1 | 81.9 | 5 | 0.968 | 0.971 | 0.487 | 2.71 | 5.74 |
| 16 | 64 | 7.1 | 81.9 | 10 | 0.980 | 0.984 | 0.977 | 3.17 | 12.92 |
| 16 | 64 | 7.1 | 81.9 | 20 | 0.986 | 0.988 | 0.985 | 3.24 | 6.51 |
| 16 | 64 | 7.1 | 81.9 | 40 | 0.990 | 0.992 | 0.990 | 3.87 | 10.58 |
| 16 | 64 | 7.1 | 81.9 | 80 | 0.996 | 0.996 | 0.995 | 3.87 | 7.75 |
| 16 | 64 | 7.1 | 81.9 | 160 | 1.000 | 1.000 | 0.999 | 4.72 | 11.13 |
| 16 | 64 | 7.1 | 81.9 | 320 | 1.000 | 1.000 | 0.999 | 5.28 | 13.04 |
| 32 | 64 | 18.0 | 81.9 | 5 | 0.958 | 0.957 | 0.479 | 2.64 | 4.57 |
| 32 | 64 | 18.0 | 81.9 | 10 | 0.972 | 0.971 | 0.971 | 2.17 | 3.66 |
| 32 | 64 | 18.0 | 81.9 | 20 | 0.976 | 0.975 | 0.976 | 2.67 | 5.05 |
| 32 | 64 | 18.0 | 81.9 | 40 | 0.988 | 0.988 | 0.988 | 2.44 | 3.98 |
| 32 | 64 | 18.0 | 81.9 | 80 | 0.994 | 0.994 | 0.994 | 3.52 | 9.99 |
| 32 | 64 | 18.0 | 81.9 | 160 | 0.996 | 0.996 | 0.996 | 3.94 | 7.66 |
| 32 | 64 | 18.0 | 81.9 | 320 | 1.000 | 1.000 | 1.000 | 5.63 | 10.53 |
| 8 | 200 | 13.8 | 81.9 | 5 | 0.968 | 0.973 | 0.496 | 2.70 | 5.65 |
| 8 | 200 | 13.8 | 81.9 | 10 | 0.990 | 0.992 | 0.980 | 2.14 | 3.71 |
| 8 | 200 | 13.8 | 81.9 | 20 | 0.998 | 0.998 | 0.996 | 2.55 | 4.98 |
| 8 | 200 | 13.8 | 81.9 | 40 | 0.998 | 0.998 | 0.999 | 2.92 | 5.85 |
| 8 | 200 | 13.8 | 81.9 | 80 | 1.000 | 1.000 | 1.000 | 2.71 | 4.39 |
| 8 | 200 | 13.8 | 81.9 | 160 | 1.000 | 1.000 | 1.000 | 3.31 | 5.97 |
| 8 | 200 | 13.8 | 81.9 | 320 | 1.000 | 1.000 | 1.000 | 4.03 | 6.44 |
| 16 | 200 | 14.3 | 81.9 | 5 | 0.992 | 0.994 | 0.499 | 2.27 | 3.90 |
| 16 | 200 | 14.3 | 81.9 | 10 | 0.994 | 0.996 | 0.992 | 1.96 | 3.18 |
| 16 | 200 | 14.3 | 81.9 | 20 | 0.996 | 0.996 | 0.996 | 2.75 | 6.52 |
| 16 | 200 | 14.3 | 81.9 | 40 | 0.998 | 0.998 | 0.999 | 2.52 | 4.05 |
| 16 | 200 | 14.3 | 81.9 | 80 | 1.000 | 1.000 | 1.000 | 3.01 | 5.01 |
| 16 | 200 | 14.3 | 81.9 | 160 | 1.000 | 1.000 | 1.000 | 3.49 | 6.69 |
| 16 | 200 | 14.3 | 81.9 | 320 | 1.000 | 1.000 | 1.000 | 4.15 | 6.30 |
| 32 | 200 | 20.9 | 81.9 | 5 | 0.998 | 0.998 | 0.500 | 2.23 | 3.86 |
| 32 | 200 | 20.9 | 81.9 | 10 | 0.998 | 0.998 | 0.999 | 2.47 | 4.21 |
| 32 | 200 | 20.9 | 81.9 | 20 | 0.998 | 0.998 | 0.999 | 2.48 | 4.23 |
| 32 | 200 | 20.9 | 81.9 | 40 | 0.998 | 0.998 | 1.000 | 3.60 | 9.30 |
| 32 | 200 | 20.9 | 81.9 | 80 | 1.000 | 1.000 | 1.000 | 3.62 | 7.84 |
| 32 | 200 | 20.9 | 81.9 | 160 | 1.000 | 1.000 | 1.000 | 4.29 | 7.81 |
| 32 | 200 | 20.9 | 81.9 | 320 | 1.000 | 1.000 | 1.000 | 5.95 | 10.31 |

### Smallest ef_search reaching eligible recall@1 of 0.99 and recall@10 of 0.95

| m | ef_construction | ef_search | recall@1 eligible | recall@10 | p95 ms | build s | index MB |
|---|---|---|---|---|---|---|---|
| 8 | 64 | 40 | 0.992 | 0.991 | 5.18 | 5.0 | 81.9 |
| 16 | 64 | 40 | 0.992 | 0.990 | 10.58 | 7.1 | 81.9 |
| 32 | 64 | 80 | 0.994 | 0.994 | 9.99 | 18.0 | 81.9 |
| 8 | 200 | 10 | 0.992 | 0.980 | 3.71 | 13.8 | 81.9 |
| 16 | 200 | 10 | 0.996 | 0.992 | 3.18 | 14.3 | 81.9 |
| 32 | 200 | 10 | 0.998 | 0.999 | 4.21 | 20.9 | 81.9 |

What the tables show:

1. **The index is the same size for every parameter set: 81.9 MB.** That is 10,000 pages of 8 KB. A
   1,536-float vector is 6,144 bytes, so each element fills a page, and its neighbour list fits in the
   remainder at these values of `m`.
2. **`ef_construction` mattered and `m` did not.** At `ef_construction = 64`, eligible recall@1 at
   `ef_search` 40 was 0.992, 0.992 and 0.988 for `m` = 8, 16 and 32. At `ef_construction = 200` it was 0.998
   for all three. At `ef_search` 10 it was 0.969, 0.984 and 0.971 against 0.992, 0.996 and 0.998. Build
   effort buys query-time speed.
3. **Build time** went from 5.0 s (`m` 8, `ef_construction` 64) to 20.9 s (`m` 32, `ef_construction` 200).
   Parallel builds are not deterministic: interrupted earlier runs of this sweep gave 0.980 and 0.988
   where this one gave 0.990 for the same two parameter sets, so differences of about 0.01 between builds
   are noise.
4. **Latency is flat at this size.** p50 stayed between 1.96 and 5.95 ms at every point, and taking
   `ef_search` from 5 to 320 added only a few milliseconds. The search is cheap beside the round trip and
   the parsing of a 15 KB literal. The p95 column is not monotonic, which is the machine's load, so do not
   read differences of a few milliseconds in it.
5. **recall@10 needs `ef_search` of at least 10**: at 5 only about 5 rows come back, which is the 0.48 to
   0.50 in the table. It matters for the measurement only, since the cache asks for one row.

## 3. The tenant filter

Index built at the pgvector defaults (`m` 16, `ef_construction` 64), with no b-tree on the filter columns
and sequential scans disabled, so the HNSW path with its filter is what runs. "returned" is the mean number
of rows out of 10. Selectivity of 10% means one tenant's rows; 1% means one tenant's and one group's.

| selectivity | iterative_scan | ef_search | recall@1 | recall@1 eligible | recall@10 | returned | p50 ms | p95 ms |
|---|---|---|---|---|---|---|---|---|
| 10% | off | 40 | 0.980 | 0.989 | 0.414 | 4.2 | 2.66 | 4.52 |
| 10% | off | 100 | 0.990 | 0.997 | 0.876 | 8.8 | 2.91 | 4.76 |
| 10% | off | 200 | 0.994 | 0.997 | 0.993 | 10.0 | 3.21 | 5.31 |
| 10% | off | 400 | 0.998 | 0.997 | 0.999 | 10.0 | 3.80 | 6.33 |
| 10% | relaxed_order | 40 | 0.988 | 0.997 | 0.989 | 10.0 | 2.21 | 3.88 |
| 10% | relaxed_order | 100 | 0.990 | 0.997 | 0.990 | 10.0 | 2.29 | 3.81 |
| 10% | relaxed_order | 200 | 0.994 | 0.997 | 0.994 | 10.0 | 2.62 | 4.10 |
| 10% | relaxed_order | 400 | 0.998 | 0.997 | 0.999 | 10.0 | 3.76 | 6.72 |
| 10% | strict_order | 40 | 0.988 | 0.997 | 0.981 | 10.0 | 2.16 | 3.67 |
| 10% | strict_order | 100 | 0.990 | 0.997 | 0.987 | 10.0 | 2.13 | 3.48 |
| 10% | strict_order | 200 | 0.994 | 0.997 | 0.993 | 10.0 | 2.53 | 3.97 |
| 10% | strict_order | 400 | 0.998 | 0.997 | 0.999 | 10.0 | 3.41 | 5.44 |
| 1% | off | 40 | 0.440 | 0.638 | 0.059 | 0.6 | 1.87 | 3.05 |
| 1% | off | 100 | 0.694 | 0.904 | 0.123 | 1.2 | 2.15 | 3.64 |
| 1% | off | 200 | 0.886 | 0.983 | 0.222 | 2.2 | 2.65 | 4.28 |
| 1% | off | 400 | 0.988 | 1.000 | 0.426 | 4.3 | 3.45 | 5.01 |
| 1% | relaxed_order | 40 | 0.980 | 1.000 | 0.976 | 10.0 | 2.12 | 3.86 |
| 1% | relaxed_order | 100 | 0.988 | 1.000 | 0.978 | 10.0 | 2.35 | 4.08 |
| 1% | relaxed_order | 200 | 0.992 | 1.000 | 0.982 | 10.0 | 2.69 | 4.16 |
| 1% | relaxed_order | 400 | 0.998 | 1.000 | 0.985 | 10.0 | 3.42 | 5.03 |
| 1% | strict_order | 40 | 0.940 | 0.994 | 0.905 | 10.0 | 2.15 | 4.12 |
| 1% | strict_order | 100 | 0.958 | 1.000 | 0.924 | 10.0 | 2.36 | 4.01 |
| 1% | strict_order | 200 | 0.986 | 1.000 | 0.944 | 10.0 | 3.19 | 6.15 |
| 1% | strict_order | 400 | 0.998 | 1.000 | 0.965 | 10.0 | 4.02 | 6.59 |

1. **Without iterative scan the filter is applied after the graph search**, to the `ef_search` candidates it
   found. At 10% selectivity and `ef_search` 40, a query returned 4.2 rows of 10; at 1%, 0.6. Recall@10 was
   0.414 and 0.059. Only a much larger `ef_search` recovers it, and at 1% even 400 returned only 4.3 rows.
   The failure is quiet: the query succeeds, with fewer rows or none.
2. **With `strict_order` or `relaxed_order` every row of every run returned all 10**, and eligible recall@1
   was 0.997 at 10% selectivity and 0.994 to 1.000 at 1%.
3. **The latency cost was not visible at this load**: p50 of 2.13 to 4.02 ms for `strict_order` against 1.87
   to 3.80 ms with it off. `strict_order` is the setting in use: results come back in exact distance order
   among those found. `PgVectorSemanticCache` sets it on every lookup, reads it back on the same
   connection, and refuses the lookup if it is not in effect, because `SET LOCAL` outside a transaction
   block only warns.

### What the planner chooses

With an ordinary b-tree index on the filter columns present and the planner free to choose:

| selectivity | plan chosen | recall@1 | recall@1 eligible | recall@10 | p50 ms | p95 ms |
|---|---|---|---|---|---|---|
| 10% | b-tree on tenant, exact sort | 1.000 | 1.000 | 1.000 | 7.48 | 11.23 |
| 1% | b-tree on tenant, exact sort | 1.000 | 1.000 | 1.000 | 2.49 | 4.50 |

At both selectivities Postgres chose the b-tree and an exact sort, so recall is 1.000 by construction. At
about 1,000 rows per partition that plan took a p50 of 7.48 ms against 2.16 ms for the HNSW plan with
`strict_order` at `ef_search` 40; at about 100 rows the two were level (2.49 ms against 2.15 ms). The cache's
real filter has five equality predicates, so its partitions are usually much smaller than one tenant's, and
**HNSW matters only for partitions large enough that the planner picks it.** Where that crossover lies was
not measured.

## 4. Is the nearest neighbour the right answer?

The sections above say how well the index finds the nearest stored request. This asks whether that request
is the right one to answer with. For each query the exact nearest stored request was found by brute force,
and it counts as correct only if it is the same question: same intent and same slot values, in whatever
wording. Anything else above the threshold is a wrong answer served from cache.

| threshold | hits | correct | wrong | wrong share of hits | paraphrases answered correctly |
|---|---|---|---|---|---|
| 0.80 | 500 (100.0%) | 11 | 489 | 97.8% | 11 of 250 (4.4%) |
| 0.85 | 500 (100.0%) | 11 | 489 | 97.8% | 11 of 250 (4.4%) |
| 0.90 | 485 (97.0%) | 10 | 475 | 97.9% | 10 of 250 (4.0%) |
| 0.92 | 453 (90.6%) | 2 | 451 | 99.6% | 2 of 250 (0.8%) |
| 0.94 | 419 (83.8%) | 1 | 418 | 99.8% | 1 of 250 (0.4%) |
| 0.95 | 381 (76.2%) | 0 | 381 | 100.0% | 0 of 250 (0.0%) |
| 0.96 | 311 (62.2%) | 0 | 311 | 100.0% | 0 of 250 (0.0%) |
| 0.97 | 220 (44.0%) | 0 | 220 | 100.0% | 0 of 250 (0.0%) |
| 0.98 | 91 (18.2%) | 0 | 91 | 100.0% | 0 of 250 (0.0%) |
| 0.99 | 6 (1.2%) | 0 | 6 | 100.0% | 0 of 250 (0.0%) |

**Not one of the 381 answers at 0.95 was the same question.** Even at 0.80, 489 of 500 hits were for a
different question. The reason is in what a threshold would have to separate:

| | count | min | p10 | median | p90 | max |
|---|---|---|---|---|---|---|
| paraphrase against its own source (should be a hit) | 250 | 0.717 | 0.779 | 0.852 | 0.905 | 0.946 |
| query against the nearest stored request when that is a different question (must not be a hit) | 489 | 0.856 | 0.930 | 0.968 | 0.985 | 0.994 |

A paraphrase scores a median of 0.852 against the very request it paraphrases. A different question with the
same wording scores a median of 0.968. The ranges overlap from 0.86 up to about 0.95, and above that every
hit is wrong, so **no threshold admits the paraphrases and refuses the lookalikes.** Embeddings weigh the
wording over the identity of the thing being asked about. Examples, in the order they occur:

- **query:** Were there duplicate payments of 6,791.87 CAD to Willow Creek Electronics?
  - the same question, other wording: Is there a duplicate 6,791.87 CAD payment for Willow Creek Electronics? (similarity 0.908)
  - nearest stored request: Were there duplicate payments of 16,267.64 CAD to Willow Creek Electronics? (similarity 0.958)
- **query:** What late items does account ACC-4144 have as of 15 September? Keep it brief.
  - the same question, other wording: Summarise the late items on account ACC-4144 for 15 September. (similarity 0.839)
  - nearest stored request: What late items does account ACC-2540 have as of 1 September? Keep it brief. (similarity 0.953)
- **query:** Which card settlements for Coral Bay Travel are still unmatched in May? Summarise.
  - the same question, other wording: Give a summary of unreconciled card settlements for Coral Bay Travel during May. (similarity 0.832)
  - nearest stored request: Which card settlements for Coral Bay Travel are still unmatched in April? Summarise. (similarity 0.980)
- **query:** Which entries on account ACC-4655 are older than 30 days? Summarise.
  - the same question, other wording: Give a brief summary of items older than 30 days on account ACC-4655. (similarity 0.834)
  - nearest stored request: Which entries on account ACC-4656 are older than 90 days? Summarise. (similarity 0.981)
- **query:** Which currency is used in: 'Wire of 19,820.76 GBP received on 7 July.'?
  - the same question, other wording: Extract the currency code from: 'Wire of 19,820.76 GBP received on 7 July.' (similarity 0.846)
  - nearest stored request: Which currency is used in: 'Wire of 5,762.26 GBP received on 1 July.'? (similarity 0.944)
- **query:** Summarise the November automatic matching performance of retail operations.
  - the same question, other wording: What was the auto-match rate for retail operations in November? (similarity 0.801)
  - nearest stored request: Summarise the December automatic matching performance of retail operations. (similarity 0.961)

The same holds for every kind of request that carries an identifier:

| intent | queries | answered at 0.95 | wrong |
|---|---|---|---|
| break-summary | 62 | 59 | 59 |
| variance-explain | 49 | 46 | 46 |
| aging | 38 | 37 | 37 |
| counterparty-note | 33 | 33 | 33 |
| failed-files | 32 | 31 | 31 |
| merchant-settlements | 31 | 30 | 30 |
| extract-currency | 26 | 25 | 25 |
| fx-tolerance | 27 | 20 | 20 |
| liquidity | 27 | 16 | 16 |
| chargebacks | 24 | 15 | 15 |
| match-rate | 18 | 15 | 15 |
| duplicates | 46 | 12 | 12 |
| nostro | 31 | 12 | 12 |
| escalation | 16 | 10 | 10 |
| net-balance | 12 | 8 | 8 |
| batch-status | 24 | 8 | 8 |
| exception-queue | 4 | 4 | 4 |
| sentiment-note | 0 | 0 | 0 |

(`sentiment-note` and `exception-queue` have few or no queries because almost every possible text of those
templates is already stored, and a query equal to a stored request is excluded by construction.)

**Consequences, all in code:**
- A registry prompt is a template with variables, which is exactly this case, so the invocation flow never
  consults the semantic cache for one (`LedgerCompletenessTest.registryPromptsSkipTheSemanticCache`). The
  exact cache, keyed by the resolved prompt checksum, still serves a genuine repeat.
- The prohibition of classification, extraction and reasoning (ADR-5) stands. This evidence extends it: even
  a summary is unsafe when the thing summarised is an entity.
- The semantic cache stays off by default and opt-in per tenant and class. A tenant should enable it only for
  free-text questions that carry no identifiers, amounts or dates.

This measures why the cache is opt-in. It does not measure how the cache behaves on such free-text traffic,
which was not available to test.

## 5. Operating point

**`m = 16`, `ef_construction = 200`, `ef_search = 40`**, set in `V4__budget_and_semantic_cache.sql` and
`gateway.cache.semantic.ef-search`.

- Eligible recall@1 of 0.998 and recall@10 of 0.999 at a p50 of 2.52 ms and a p95 of 4.05 ms on this machine.
- `ef_construction = 200` rather than 64 because it bought the same recall at a quarter or less of the `ef_search`.
  The price is a slower build (14.3 s against 7.1 s for `m` 16) and a heavier insert on every cache write.
- `m = 16` rather than 8 because `m` made no difference here and 16 leaves headroom as the index grows;
  `m = 32` cost more to build and gained nothing.
- `ef_search = 40` rather than 10, which already reached 0.996: the margin is for growth, since recall at a
  fixed `ef_search` falls as the index grows.

## 6. What this does not show

- **One run, one machine, a loaded one.** Latency is indicative. Recall carries about 0.01 of build-to-build noise.
- **A synthetic corpus.** It shows how the index and the similarity measure behave on templated requests of
  this kind. It does not show the hit rate, the savings or the wrong-answer rate of any real workload.
- **10,000 vectors.** Recall at a fixed `ef_search` falls as an index grows, and the planner's choice
  changes with partition size. Re-run the sweep at a deployment's real size before relying on these numbers.
- **Insert cost.** Build time for 10,000 vectors is not the cost of one online insert, which was not measured.
  Each semantic cache write runs one, after the ledger commit and before the response returns.
- **One query at a time.** Behaviour under concurrency was not measured.
- **Two selectivities and uniform interleaving** of tenants. A real tenant mix is skewed.
- **pgvector 0.8.6.** Iterative scan needs 0.8.0 or later.

## 7. Reproduce

The first run embeds the corpus with the real model, which is a paid call of about 0.004 USD, and caches the
vectors under the git-ignored `private/hnsw/`. Later runs read the cache and need no key.

```bash
set -a && . ./.env && set +a      # first run only: loads OPENAI_API_KEY into this shell, never echoed
./mvnw -B -ntp -pl gateway-adapters verify -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false \
       -Dit.test=HnswRecallEvalIT -Dit.excludedGroups=none          # about 15 minutes
./mvnw -B -ntp -pl gateway-adapters verify -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false \
       -Dit.test=SemanticThresholdEvalIT -Dit.excludedGroups=none   # about 25 seconds, no database
```

Output goes to `gateway-adapters/target/hnsw-sweep/`. A small version of the harness runs in the normal build
(`HnswSweepSmokeIT`) and checks the ground truth and the recall arithmetic.

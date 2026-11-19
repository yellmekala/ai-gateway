// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.hnsw;

import org.postgresql.PGConnection;

import javax.sql.DataSource;
import java.io.StringReader;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * Measures pgvector's HNSW index against exact search, on the query the semantic cache runs.
 * <p>
 * Three questions, in order:
 * <ol>
 *   <li><b>Unfiltered.</b> How do {@code m} and {@code ef_construction} (fixed at build) and
 *       {@code ef_search} (set per query) trade recall against latency, build time and index size?</li>
 *   <li><b>Filtered.</b> The cache query always carries a tenant filter. How much recall does that cost,
 *       and does {@code hnsw.iterative_scan} win it back? Tenants are interleaved uniformly across the
 *       corpus, the worst case: every neighbourhood is shared by every tenant.</li>
 *   <li><b>Planner.</b> With an ordinary b-tree index on the filter columns present, which plan does
 *       Postgres actually choose, and what does it cost?</li>
 * </ol>
 * Recall is measured against exact search run by Postgres itself (sequential scan, no index), by
 * distance rather than by id, so identical or equidistant vectors cannot count as misses. Latency is
 * wall time per query through JDBC on one connection, sequentially, after a warm-up, for the
 * {@code LIMIT 1} query the cache issues. Everything is one run on one machine; the report says so.
 */
public final class HnswSweep {

    public static final int K = 10;
    static final double EPS = 1e-7;
    /**
     * A query is hit-eligible when its exact nearest neighbour has at least this cosine similarity: the
     * only queries a cache with this threshold could answer. Recall on them is the complement of the
     * cache's false-miss rate. Missing a neighbour for any other query costs nothing.
     */
    static final double ELIGIBLE_SIMILARITY = 0.90;
    static final int TENANTS = 10;
    static final int GROUPS = 10;

    private HnswSweep() {
    }

    public record Data(List<float[]> corpus, List<float[]> queries, int[] queryTenant, int[] queryGroup) {
    }

    public record Config(int m, int efConstruction) {
    }

    /** {@code repeats}: timed passes per point; the one with the lowest p50 is reported. */
    public record Grid(List<Config> configs, int[] efSearch, Config filteredConfig, int[] filteredEfSearch,
                       int warmup, int repeats) {
    }

    public record Build(Config config, double seconds, long indexBytes) {
    }

    public record Point(Config config, int efSearch, double recall1, double recallEligible, double recallK,
                        double p50Ms, double p95Ms) {
    }

    public record FilteredPoint(String selectivity, String iterativeScan, int efSearch, double recall1,
                                double recallEligible, double recallK, double meanReturned, double p50Ms,
                                double p95Ms) {
    }

    public record PlannerPoint(String selectivity, String plan, double recall1, double recallEligible,
                               double recallK, double p50Ms, double p95Ms) {
    }

    public record Environment(String postgres, String pgvector, int cores, String os, String java, long corpus,
                              long queries, int dimensions) {
    }

    /** How latency was taken, and how busy the machine was while it was. */
    public record Timing(int warmup, int repeats, double meanCpuLoadPercent, double maxCpuLoadPercent) {
    }

    /** How many queries are hit-eligible at each selectivity (the filtered exact neighbour decides). */
    public record Eligible(double threshold, int unfiltered, int tenPercent, int onePercent) {
    }

    public record Results(Environment environment, List<Build> builds, List<Point> unfiltered,
                          List<FilteredPoint> filtered, List<PlannerPoint> planner, double exactTop1Mean,
                          double[] exactTop1Share, Eligible eligible, Timing timing) {
    }

    /** Which rows a query may return. */
    enum Level {
        ALL("100%", ""),
        TEN("10%", "WHERE tenant_id = ?"),
        ONE("1%", "WHERE tenant_id = ? AND grp = ?");

        final String label;
        final String where;

        Level(String label, String where) {
            this.label = label;
            this.where = where;
        }
    }

    static int tenantOf(int corpusIndex) {
        return corpusIndex % TENANTS;
    }

    static int groupOf(int corpusIndex) {
        return (corpusIndex / TENANTS) % GROUPS;
    }

    /** Exact top-K distances per query: the ground truth, computed by sequential scan. */
    private record Truth(double[][] distances) {
    }

    private record Measure(double recall1, double recallEligible, double recallK, double meanReturned, double p50Ms,
                           double p95Ms) {
    }

    public static Results run(DataSource dataSource, Data data, Grid grid, Consumer<String> log) throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(true);
            exec(c, "CREATE EXTENSION IF NOT EXISTS vector WITH SCHEMA public");
            Environment env = environment(c, data);
            log.accept("loading " + data.corpus().size() + " vectors");
            load(c, data.corpus());

            log.accept("exact ground truth (sequential scan)");
            Truth all = truth(c, data, Level.ALL);
            Truth ten = truth(c, data, Level.TEN);
            Truth one = truth(c, data, Level.ONE);
            double[] top1 = new double[all.distances().length];
            for (int i = 0; i < top1.length; i++) {
                top1[i] = 1.0 - all.distances()[i][0];
            }
            double mean = Arrays.stream(top1).average().orElse(0);
            double[] share = {share(top1, 0.95), share(top1, 0.90), share(top1, 0.85)};

            List<Double> cpu = new ArrayList<>();
            List<Build> builds = new ArrayList<>();
            List<Point> unfiltered = new ArrayList<>();
            for (Config config : grid.configs()) {
                Build build = buildIndex(c, config);
                builds.add(build);
                log.accept(String.format(Locale.ROOT, "built m=%d ef_construction=%d in %.1fs (%.1f MB)", config.m(),
                        config.efConstruction(), build.seconds(), build.indexBytes() / 1e6));
                for (int ef : grid.efSearch()) {
                    exec(c, "SET hnsw.ef_search = " + ef);
                    Measure m = measure(c, data, Level.ALL, all, grid, cpu);
                    unfiltered.add(new Point(config, ef, m.recall1(), m.recallEligible(), m.recallK(), m.p50Ms(), m.p95Ms()));
                    log.accept(String.format(Locale.ROOT,
                            "  ef_search=%d recall@1=%.3f eligible=%.3f recall@%d=%.3f p95=%.2fms", ef, m.recall1(),
                            m.recallEligible(), K, m.recallK(), m.p95Ms()));
                }
            }

            // Filtered, forcing the HNSW path: no b-tree on the filter columns, sequential scans off.
            buildIndex(c, grid.filteredConfig());
            exec(c, "SET enable_seqscan = off");
            List<FilteredPoint> filtered = new ArrayList<>();
            for (Level level : new Level[]{Level.TEN, Level.ONE}) {
                Truth truth = level == Level.TEN ? ten : one;
                for (String mode : new String[]{"off", "relaxed_order", "strict_order"}) {
                    exec(c, "SET hnsw.iterative_scan = " + mode);
                    for (int ef : grid.filteredEfSearch()) {
                        exec(c, "SET hnsw.ef_search = " + ef);
                        Measure m = measure(c, data, level, truth, grid, cpu);
                        filtered.add(new FilteredPoint(level.label, mode, ef, m.recall1(), m.recallEligible(),
                                m.recallK(), m.meanReturned(), m.p50Ms(), m.p95Ms()));
                        log.accept(String.format(Locale.ROOT, "  filtered %s iterative=%s ef_search=%d recall@1=%.3f p95=%.2fms",
                                level.label, mode, ef, m.recall1(), m.p95Ms()));
                    }
                }
            }

            // Planner: add the b-tree, give the planner its normal freedom, and see what it picks.
            exec(c, "RESET enable_seqscan");
            exec(c, "SET hnsw.iterative_scan = strict_order");
            exec(c, "SET hnsw.ef_search = " + grid.filteredEfSearch()[grid.filteredEfSearch().length / 2]);
            exec(c, "CREATE INDEX idx_sweep_tenant ON sweep_vec (tenant_id, grp)");
            exec(c, "ANALYZE sweep_vec");
            List<PlannerPoint> planner = new ArrayList<>();
            for (Level level : new Level[]{Level.TEN, Level.ONE}) {
                Truth truth = level == Level.TEN ? ten : one;
                String plan = plan(c, data, level);
                Measure m = measure(c, data, level, truth, grid, cpu);
                planner.add(new PlannerPoint(level.label, plan, m.recall1(), m.recallEligible(), m.recallK(), m.p50Ms(),
                        m.p95Ms()));
                log.accept(String.format(Locale.ROOT, "  planner %s -> %s recall@1=%.3f p95=%.2fms", level.label, plan,
                        m.recall1(), m.p95Ms()));
            }
            double meanCpu = cpu.stream().filter(v -> !v.isNaN()).mapToDouble(Double::doubleValue).average().orElse(Double.NaN);
            double maxCpu = cpu.stream().filter(v -> !v.isNaN()).mapToDouble(Double::doubleValue).max().orElse(Double.NaN);
            Eligible eligible = new Eligible(ELIGIBLE_SIMILARITY, eligibleCount(all), eligibleCount(ten),
                    eligibleCount(one));
            return new Results(env, builds, unfiltered, filtered, planner, mean, share, eligible,
                    new Timing(grid.warmup(), grid.repeats(), meanCpu, maxCpu));
        }
    }

    // ---------------------------------------------------------------- loading and truth

    private static void load(Connection c, List<float[]> corpus) throws SQLException {
        exec(c, "CREATE EXTENSION IF NOT EXISTS vector WITH SCHEMA public");
        exec(c, "DROP SCHEMA IF EXISTS hnsw_sweep CASCADE");
        exec(c, "CREATE SCHEMA hnsw_sweep");
        exec(c, "SET search_path = hnsw_sweep, public");
        exec(c, "CREATE TABLE sweep_vec (id integer PRIMARY KEY, tenant_id integer NOT NULL, grp integer NOT NULL, "
                + "embedding public.vector(" + corpus.get(0).length + ") NOT NULL)");
        PGConnection pg = c.unwrap(PGConnection.class);
        StringBuilder chunk = new StringBuilder();
        for (int i = 0; i < corpus.size(); i++) {
            chunk.append(i).append('\t').append(tenantOf(i)).append('\t').append(groupOf(i)).append('\t')
                    .append(literal(corpus.get(i))).append('\n');
            if ((i + 1) % 500 == 0 || i == corpus.size() - 1) {
                try {
                    pg.getCopyAPI().copyIn("COPY sweep_vec (id, tenant_id, grp, embedding) FROM STDIN",
                            new StringReader(chunk.toString()));
                } catch (java.io.IOException e) {
                    throw new SQLException(e);
                }
                chunk.setLength(0);
            }
        }
        exec(c, "ANALYZE sweep_vec");
    }

    private static Truth truth(Connection c, Data data, Level level) throws SQLException {
        exec(c, "SET enable_indexscan = off");
        exec(c, "SET enable_bitmapscan = off");
        exec(c, "SET enable_seqscan = on");
        try {
            double[][] distances = new double[data.queries().size()][];
            for (int q = 0; q < distances.length; q++) {
                distances[q] = distances(c, data, level, q, K);
            }
            return new Truth(distances);
        } finally {
            exec(c, "RESET enable_indexscan");
            exec(c, "RESET enable_bitmapscan");
            exec(c, "RESET enable_seqscan");
        }
    }

    // ---------------------------------------------------------------- index

    private static Build buildIndex(Connection c, Config config) throws SQLException {
        exec(c, "DROP INDEX IF EXISTS idx_sweep_hnsw");
        exec(c, "SET maintenance_work_mem = '1GB'");
        String create = "CREATE INDEX idx_sweep_hnsw ON sweep_vec USING hnsw (embedding public.vector_cosine_ops) "
                + "WITH (m = " + config.m() + ", ef_construction = " + config.efConstruction() + ")";
        long start = System.nanoTime();
        try {
            exec(c, "SET max_parallel_maintenance_workers = 4");
            exec(c, create);
        } catch (SQLException sharedMemory) {
            // A container's small /dev/shm can refuse a parallel build. Build serially instead.
            exec(c, "DROP INDEX IF EXISTS idx_sweep_hnsw");
            exec(c, "SET max_parallel_maintenance_workers = 0");
            start = System.nanoTime();
            exec(c, create);
        }
        double seconds = (System.nanoTime() - start) / 1e9;
        long bytes;
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(
                "SELECT pg_relation_size('hnsw_sweep.idx_sweep_hnsw')")) {
            rs.next();
            bytes = rs.getLong(1);
        }
        return new Build(config, seconds, bytes);
    }

    // ---------------------------------------------------------------- measurement

    /**
     * Recall from a LIMIT K pass, latency from LIMIT 1 passes: the query the cache really issues.
     * Latency is the best of {@code grid.repeats()} timed passes, chosen by lowest p50. On a shared
     * machine another process can only slow a pass down, so the fastest pass is the closest to the
     * query's own cost. System CPU load is sampled after each pass and reported beside the table.
     */
    private static Measure measure(Connection c, Data data, Level level, Truth truth, Grid grid, List<Double> cpu)
            throws SQLException {
        int n = data.queries().size();
        double hit1 = 0;
        double hitK = 0;
        double returned = 0;
        int eligible = 0;
        int eligibleHit = 0;
        for (int q = 0; q < n; q++) {
            double[] exact = truth.distances()[q];
            double[] ann = distances(c, data, level, q, K);
            returned += ann.length;
            boolean found1 = ann.length > 0 && ann[0] <= exact[0] + EPS;
            if (found1) {
                hit1++;
            }
            if (1.0 - exact[0] >= ELIGIBLE_SIMILARITY) {
                eligible++;
                if (found1) {
                    eligibleHit++;
                }
            }
            int found = 0;
            double kth = exact[exact.length - 1];
            for (double d : ann) {
                if (d <= kth + EPS) {
                    found++;
                }
            }
            hitK += (double) Math.min(found, exact.length) / exact.length;
        }
        long[] best = null;
        double bestP50 = Double.MAX_VALUE;
        for (int pass = 0; pass < Math.max(1, grid.repeats()); pass++) {
            long[] nanos = timedPass(c, data, level, pass == 0 ? grid.warmup() : 0);
            cpu.add(systemCpuLoad());
            Arrays.sort(nanos);
            double p50 = percentile(nanos, 0.50);
            if (p50 < bestP50) {
                bestP50 = p50;
                best = nanos;
            }
        }
        return new Measure(hit1 / n, eligible == 0 ? Double.NaN : (double) eligibleHit / eligible, hitK / n,
                returned / n, percentile(best, 0.50), percentile(best, 0.95));
    }

    private static long[] timedPass(Connection c, Data data, Level level, int warmup) throws SQLException {
        int n = data.queries().size();
        long[] nanos = new long[n];
        String sql = "SELECT id FROM sweep_vec " + level.where + " ORDER BY embedding OPERATOR(public.<=>) "
                + "CAST(? AS public.vector) LIMIT 1";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int q = 0; q < n + warmup; q++) {
                int idx = q % n;
                int p = bindFilter(ps, level, data, idx);
                ps.setString(p, literal(data.queries().get(idx)));
                long start = System.nanoTime();
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        rs.getInt(1);
                    }
                }
                long elapsed = System.nanoTime() - start;
                if (q >= warmup) {
                    nanos[q - warmup] = elapsed;
                }
            }
        }
        return nanos;
    }

    /** Whole-system CPU load in percent over the interval since the last call; NaN if unavailable. */
    private static double systemCpuLoad() {
        java.lang.management.OperatingSystemMXBean os = java.lang.management.ManagementFactory.getOperatingSystemMXBean();
        if (os instanceof com.sun.management.OperatingSystemMXBean sun) {
            double load = sun.getCpuLoad();
            return load < 0 ? Double.NaN : load * 100.0;
        }
        return Double.NaN;
    }

    private static double[] distances(Connection c, Data data, Level level, int q, int limit) throws SQLException {
        String sql = "SELECT embedding OPERATOR(public.<=>) CAST(? AS public.vector) AS dist FROM sweep_vec "
                + level.where + " ORDER BY embedding OPERATOR(public.<=>) CAST(? AS public.vector) LIMIT " + limit;
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, literal(data.queries().get(q)));
            int p = bindFilter(ps, level, data, q, 2);
            ps.setString(p, literal(data.queries().get(q)));
            List<Double> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getDouble(1));
                }
            }
            return out.stream().mapToDouble(Double::doubleValue).toArray();
        }
    }

    private static int bindFilter(PreparedStatement ps, Level level, Data data, int q) throws SQLException {
        return bindFilter(ps, level, data, q, 1);
    }

    /** Binds the filter values starting at {@code first}; returns the index of the next free parameter. */
    private static int bindFilter(PreparedStatement ps, Level level, Data data, int q, int first) throws SQLException {
        int p = first;
        if (level != Level.ALL) {
            ps.setInt(p++, data.queryTenant()[q]);
        }
        if (level == Level.ONE) {
            ps.setInt(p++, data.queryGroup()[q]);
        }
        return p;
    }

    private static String plan(Connection c, Data data, Level level) throws SQLException {
        String filter = switch (level) {
            case ALL -> "";
            case TEN -> "WHERE tenant_id = " + data.queryTenant()[0];
            case ONE -> "WHERE tenant_id = " + data.queryTenant()[0] + " AND grp = " + data.queryGroup()[0];
        };
        String sql = "EXPLAIN (COSTS OFF) SELECT id FROM sweep_vec " + filter
                + " ORDER BY embedding OPERATOR(public.<=>) CAST('" + literal(data.queries().get(0))
                + "' AS public.vector) LIMIT 1";
        StringBuilder text = new StringBuilder();
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            while (rs.next()) {
                text.append(rs.getString(1)).append('\n');
            }
        }
        String plan = text.toString();
        if (plan.contains("idx_sweep_hnsw")) {
            return "HNSW index scan";
        }
        if (plan.contains("idx_sweep_tenant")) {
            return "b-tree on tenant, exact sort";
        }
        if (plan.contains("Seq Scan")) {
            return "sequential scan, exact sort";
        }
        return "other: " + plan.lines().findFirst().orElse("?");
    }

    // ---------------------------------------------------------------- helpers

    private static Environment environment(Connection c, Data data) throws SQLException {
        String postgres;
        String pgvector;
        try (Statement s = c.createStatement()) {
            try (ResultSet rs = s.executeQuery("SHOW server_version")) {
                rs.next();
                postgres = rs.getString(1);
            }
            try (ResultSet rs = s.executeQuery("SELECT extversion FROM pg_extension WHERE extname = 'vector'")) {
                rs.next();
                pgvector = rs.getString(1);
            }
        }
        return new Environment(postgres, pgvector, Runtime.getRuntime().availableProcessors(),
                System.getProperty("os.name"), System.getProperty("java.version"), data.corpus().size(),
                data.queries().size(), data.corpus().get(0).length);
    }

    private static void exec(Connection c, String sql) throws SQLException {
        try (Statement s = c.createStatement()) {
            s.execute(sql);
        }
    }

    static String literal(float[] v) {
        StringBuilder b = new StringBuilder(v.length * 10).append('[');
        for (int i = 0; i < v.length; i++) {
            if (i > 0) {
                b.append(',');
            }
            b.append(v[i]);
        }
        return b.append(']').toString();
    }

    private static double percentile(long[] sortedNanos, double p) {
        int rank = (int) Math.ceil(p * sortedNanos.length) - 1;
        return sortedNanos[Math.max(0, Math.min(rank, sortedNanos.length - 1))] / 1e6;
    }

    private static int eligibleCount(Truth truth) {
        int count = 0;
        for (double[] d : truth.distances()) {
            if (1.0 - d[0] >= ELIGIBLE_SIMILARITY) {
                count++;
            }
        }
        return count;
    }

    private static double share(double[] similarities, double threshold) {
        return Arrays.stream(similarities).filter(s -> s >= threshold).count() / (double) similarities.length;
    }

    // ---------------------------------------------------------------- report

    public static String markdown(Results r, String title) {
        StringBuilder md = new StringBuilder();
        Environment e = r.environment();
        md.append("# ").append(title).append("\n\n");
        md.append("## Environment\n\n");
        md.append("- PostgreSQL ").append(e.postgres()).append(", pgvector ").append(e.pgvector())
                .append(", in a Docker container on the same machine as the client\n");
        md.append("- ").append(e.cores()).append(" logical cores visible to the JVM, ").append(e.os()).append(", Java ")
                .append(e.java()).append('\n');
        md.append("- ").append(e.corpus()).append(" corpus vectors, ").append(e.queries()).append(" queries, ")
                .append(e.dimensions()).append(" dimensions, cosine distance\n");
        Timing t = r.timing();
        md.append(String.format(Locale.ROOT,
                "- Latency: best of %d timed passes of %d queries each (after %d warm-up queries), chosen by lowest p50, "
                        + "through JDBC on one connection, one query at a time. System CPU load sampled after each pass: "
                        + "mean %.0f%%, max %.0f%%. This is a development machine running other programs, not a "
                        + "benchmark rig; latency is indicative, recall is not affected by load.%n%n",
                t.repeats(), e.queries(), t.warmup(), t.meanCpuLoadPercent(), t.maxCpuLoadPercent()));
        md.append(String.format(Locale.ROOT,
                "Nearest-neighbour similarity of the queries (exact search): mean %.3f; at or above 0.95 for %.1f%% of "
                        + "queries, at or above 0.90 for %.1f%%, at or above 0.85 for %.1f%%.%n%n", r.exactTop1Mean(),
                r.exactTop1Share()[0] * 100, r.exactTop1Share()[1] * 100, r.exactTop1Share()[2] * 100));
        Eligible el = r.eligible();
        md.append(String.format(Locale.ROOT,
                "**Hit-eligible** queries are those whose exact nearest neighbour has cosine similarity of at least "
                        + "%.2f: the only ones a cache with that threshold could answer. Recall on them is the "
                        + "complement of the cache's false-miss rate, and it is the column to read. Eligible queries: "
                        + "%d of %d unfiltered, %d of %d within one tenant (10%%), %d of %d within one tenant and "
                        + "group (1%%).%n%n", el.threshold(), el.unfiltered(), e.queries(), el.tenPercent(),
                e.queries(), el.onePercent(), e.queries()));

        md.append("## 1. Unfiltered: build parameters and ef_search\n\n");
        md.append("| m | ef_construction | build s | index MB | ef_search | recall@1 | recall@1 eligible | recall@")
                .append(K).append(" | p50 ms | p95 ms |\n|---|---|---|---|---|---|---|---|---|---|\n");
        for (Point p : r.unfiltered()) {
            Build b = r.builds().stream().filter(x -> x.config().equals(p.config())).findFirst().orElseThrow();
            md.append(String.format(Locale.ROOT, "| %d | %d | %.1f | %.1f | %d | %.3f | %.3f | %.3f | %.2f | %.2f |%n",
                    p.config().m(), p.config().efConstruction(), b.seconds(), b.indexBytes() / 1e6, p.efSearch(),
                    p.recall1(), p.recallEligible(), p.recallK(), p.p50Ms(), p.p95Ms()));
        }

        md.append("\n### Smallest ef_search reaching eligible recall@1 >= 0.99 and recall@").append(K)
                .append(" >= 0.95\n\n");
        md.append("| m | ef_construction | ef_search | recall@1 eligible | recall@").append(K)
                .append(" | p95 ms | build s | index MB |\n").append("|---|---|---|---|---|---|---|---|\n");
        for (Build b : r.builds()) {
            r.unfiltered().stream().filter(p -> p.config().equals(b.config()) && p.recallEligible() >= 0.99
                            && p.recallK() >= 0.95)
                    .findFirst().ifPresentOrElse(
                            p -> md.append(String.format(Locale.ROOT, "| %d | %d | %d | %.3f | %.3f | %.2f | %.1f | %.1f |%n",
                                    b.config().m(), b.config().efConstruction(), p.efSearch(), p.recallEligible(),
                                    p.recallK(), p.p95Ms(), b.seconds(), b.indexBytes() / 1e6)),
                            () -> md.append(String.format(Locale.ROOT, "| %d | %d | not reached in the sweep | | | | %.1f | %.1f |%n",
                                    b.config().m(), b.config().efConstruction(), b.seconds(), b.indexBytes() / 1e6)));
        }

        md.append("\n## 2. Filtered by tenant, forcing the HNSW path\n\n");
        md.append("Tenants are interleaved uniformly, so each filtered query sees a neighbourhood shared by every "
                + "tenant. \"returned\" is the mean number of rows the query returned out of ").append(K).append(".\n\n");
        md.append("| selectivity | iterative_scan | ef_search | recall@1 | recall@1 eligible | recall@").append(K)
                .append(" | returned | p50 ms | p95 ms |\n|---|---|---|---|---|---|---|---|---|\n");
        for (FilteredPoint p : r.filtered()) {
            md.append(String.format(Locale.ROOT, "| %s | %s | %d | %.3f | %.3f | %.3f | %.1f | %.2f | %.2f |%n",
                    p.selectivity(), p.iterativeScan(), p.efSearch(), p.recall1(), p.recallEligible(), p.recallK(),
                    p.meanReturned(), p.p50Ms(), p.p95Ms()));
        }

        md.append("\n## 3. What the planner chooses with a b-tree index on the filter columns present\n\n");
        md.append("| selectivity | plan chosen | recall@1 | recall@1 eligible | recall@").append(K)
                .append(" | p50 ms | p95 ms |\n").append("|---|---|---|---|---|---|---|\n");
        for (PlannerPoint p : r.planner()) {
            md.append(String.format(Locale.ROOT, "| %s | %s | %.3f | %.3f | %.3f | %.2f | %.2f |%n", p.selectivity(),
                    p.plan(), p.recall1(), p.recallEligible(), p.recallK(), p.p50Ms(), p.p95Ms()));
        }
        return md.toString();
    }
}

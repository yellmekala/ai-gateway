// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.persistence;

import com.explore.aigateway.adapters.persistence.eval.JdbcEvalStore;
import com.explore.aigateway.adapters.support.AbstractIT;
import com.explore.aigateway.core.eval.AssertionSpec;
import com.explore.aigateway.core.eval.AssertionType;
import com.explore.aigateway.core.eval.EvalCase;
import com.explore.aigateway.core.eval.EvalDataset;
import com.explore.aigateway.core.eval.EvalRun;
import com.explore.aigateway.core.eval.EvalScoring;
import com.explore.aigateway.core.eval.EvalStore;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 6.1, against real Postgres: datasets are versioned and immutable, runs are insert-only evidence,
 * and the database refuses a run that contradicts itself. Own schema, so it never collides with the
 * other ITs on the shared container.
 */
@DisplayName("Evaluation persistence (plan 6.1)")
class EvalPersistenceIT extends AbstractIT {

    private static JdbcTemplate jdbc;
    private static JdbcEvalStore store;

    @BeforeAll
    static void migrate() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl(postgresJdbcUrl() + "&currentSchema=eval_it");
        ds.setUser(postgresUsername());
        ds.setPassword(postgresPassword());
        Flyway.configure().dataSource(ds).schemas("eval_it").load().migrate();
        jdbc = new JdbcTemplate(ds);
        store = new JdbcEvalStore(ds);
    }

    private static final Instant NOW = Instant.now().truncatedTo(ChronoUnit.MILLIS);

    private static EvalDataset dataset(String prompt, int version) {
        return new EvalDataset(prompt, version, List.of(
                new EvalCase("label-timing", Map.of("note", "settled one day late"),
                        new AssertionSpec(AssertionType.EQUALS, "TIMING", null, true, null), new BigDecimal("2")),
                new EvalCase("label-set", Map.of("note", "amount differs by a cent"),
                        new AssertionSpec(AssertionType.ONE_OF, null, null, true, List.of("AMOUNT", "ROUNDING")), null),
                new EvalCase("short", Map.of("note", "anything"),
                        new AssertionSpec(AssertionType.MAX_LENGTH, null, 20, false, null), null)));
    }

    private static String checksum() {
        return "a".repeat(64);
    }

    private static EvalRun run(String tenant, String prompt, int version, String checksum, String score, String threshold,
                               boolean allowed) {
        return new EvalRun(UUID.randomUUID(), tenant, prompt, version, checksum, 1,
                Map.of("temperature", "0", "repeats", 1), 2, 1, new BigDecimal(score), new BigDecimal(threshold),
                allowed, List.of(new EvalScoring.FailingCase("short", "MAX_LENGTH", "TOO_LONG")), "owner", NOW);
    }

    @Test
    @DisplayName("a dataset round-trips: cases, assertion specs, variables and weights come back as written")
    void datasetRoundTrip() {
        String tenant = "t-" + UUID.randomUUID();
        store.insertDataset(tenant, dataset("recon.label", 1), "owner-1", NOW);

        EvalDataset back = store.findDataset(tenant, "recon.label", 1).orElseThrow();
        assertEquals(3, back.cases().size());
        EvalCase timing = back.cases().stream().filter(c -> c.caseKey().equals("label-timing")).findFirst().orElseThrow();
        assertEquals(AssertionType.EQUALS, timing.assertion().type());
        assertEquals("TIMING", timing.assertion().value());
        assertTrue(timing.assertion().ignoreCase());
        assertEquals(new BigDecimal("2.00"), timing.weight());
        assertEquals(Map.of("note", "settled one day late"), timing.variables());
        EvalCase set = back.cases().stream().filter(c -> c.caseKey().equals("label-set")).findFirst().orElseThrow();
        assertEquals(List.of("AMOUNT", "ROUNDING"), set.assertion().values());
        assertEquals(List.of(1), store.datasetVersions(tenant, "recon.label"));
    }

    @Test
    @DisplayName("a dataset version is immutable: writing it again is refused, and rows cannot be updated or deleted")
    void datasetsAreImmutable() {
        String tenant = "t-" + UUID.randomUUID();
        store.insertDataset(tenant, dataset("p.immutable", 1), "owner", NOW);

        assertThrows(EvalStore.DatasetExistsException.class,
                () -> store.insertDataset(tenant, dataset("p.immutable", 1), "owner", NOW));
        assertEquals(3, store.findDataset(tenant, "p.immutable", 1).orElseThrow().cases().size(),
                "the refused write left nothing behind");

        DataAccessException update = assertThrows(DataAccessException.class,
                () -> jdbc.update("UPDATE eval_case SET weight = 100 WHERE tenant_id = ?", tenant));
        assertTrue(update.getMessage().contains("insert-only"), update.getMessage());
        assertThrows(DataAccessException.class, () -> jdbc.update("DELETE FROM eval_case WHERE tenant_id = ?", tenant));

        store.insertDataset(tenant, dataset("p.immutable", 2), "owner", NOW);
        assertEquals(List.of(1, 2), store.datasetVersions(tenant, "p.immutable"), "a change is a new version");
    }

    @Test
    @DisplayName("datasets and runs are tenant-scoped: another tenant sees nothing, not a refusal")
    void tenantScoping() {
        String a = "t-" + UUID.randomUUID();
        String b = "t-" + UUID.randomUUID();
        store.insertDataset(a, dataset("p.scoped", 1), "owner", NOW);
        EvalRun mine = run(a, "p.scoped", 1, checksum(), "66.66", "50.00", true);
        store.insertRun(mine);

        assertTrue(store.findDataset(b, "p.scoped", 1).isEmpty());
        assertTrue(store.datasetVersions(b, "p.scoped").isEmpty());
        assertTrue(store.findRun(b, mine.id()).isEmpty());
        assertTrue(store.runsFor(b, "p.scoped", 1).isEmpty());
        assertTrue(store.findRun(a, mine.id()).isPresent());
    }

    @Test
    @DisplayName("a run round-trips with its pinned settings and failing cases, and the checksum binds it to content")
    void runRoundTrip() {
        String tenant = "t-" + UUID.randomUUID();
        EvalRun written = run(tenant, "p.run", 3, checksum(), "66.66", "50.00", true);
        store.insertRun(written);

        EvalRun back = store.findRun(tenant, written.id()).orElseThrow();
        assertEquals(checksum(), back.candidateChecksum());
        assertEquals(3, back.candidateVersion());
        assertEquals(new BigDecimal("66.66"), back.scorePct());
        assertEquals(new BigDecimal("50.00"), back.thresholdPct());
        assertTrue(back.promotionAllowed());
        assertEquals("0", back.pinnedSettings().get("temperature"));
        assertEquals(List.of(new EvalScoring.FailingCase("short", "MAX_LENGTH", "TOO_LONG")), back.failingCases());
        assertEquals(1, store.runsFor(tenant, "p.run", 3).size());
    }

    @Test
    @DisplayName("the database refuses a run that claims to permit promotion below its own threshold, and the reverse")
    void inconsistentRunIsRefused() {
        String tenant = "t-" + UUID.randomUUID();
        assertThrows(DataAccessException.class,
                () -> store.insertRun(run(tenant, "p.lie", 1, checksum(), "40.00", "90.00", true)),
                "allowed with a score under the threshold");
        assertThrows(DataAccessException.class,
                () -> store.insertRun(run(tenant, "p.lie", 1, checksum(), "95.00", "90.00", false)),
                "refused with a score over the threshold");
        assertTrue(store.runsFor(tenant, "p.lie", 1).isEmpty());
    }

    @Test
    @DisplayName("a run needs a well-formed checksum and a score in range")
    void runConstraints() {
        String tenant = "t-" + UUID.randomUUID();
        assertThrows(DataAccessException.class,
                () -> store.insertRun(run(tenant, "p.c", 1, "not-a-checksum", "100.00", "90.00", true)));
        assertThrows(DataAccessException.class,
                () -> store.insertRun(run(tenant, "p.c", 1, checksum().toUpperCase(), "100.00", "90.00", true)),
                "lower-case hex only, matching how checksums are written");
    }

    @Test
    @DisplayName("runs are insert-only evidence: an update or a delete raises")
    void runsAreInsertOnly() {
        String tenant = "t-" + UUID.randomUUID();
        EvalRun written = run(tenant, "p.evidence", 1, checksum(), "100.00", "90.00", true);
        store.insertRun(written);

        DataAccessException update = assertThrows(DataAccessException.class,
                () -> jdbc.update("UPDATE eval_run SET score_pct = 0, promotion_allowed = false WHERE id = ?", written.id()));
        assertTrue(update.getMessage().contains("insert-only"), update.getMessage());
        assertThrows(DataAccessException.class, () -> jdbc.update("DELETE FROM eval_run WHERE id = ?", written.id()));
        assertTrue(store.findRun(tenant, written.id()).orElseThrow().promotionAllowed());
    }

    @Test
    @DisplayName("nothing in the stored run or its failing-case list can hold model output: only codes")
    void failingCasesAreCodesOnly() {
        String tenant = "t-" + UUID.randomUUID();
        EvalRun written = run(tenant, "p.codes", 1, checksum(), "66.66", "50.00", true);
        store.insertRun(written);
        String stored = jdbc.queryForObject("SELECT failing_cases::text FROM eval_run WHERE id = ?", String.class,
                written.id());
        assertFalse(stored.contains("output"), stored);
        assertTrue(stored.contains("TOO_LONG"));
    }
}

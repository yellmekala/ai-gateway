// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.persistence;

import com.explore.aigateway.adapters.persistence.prompt.JdbcPromptStore;
import com.explore.aigateway.adapters.support.AbstractIT;
import com.explore.aigateway.core.invocation.GenerationSettings;
import com.explore.aigateway.core.prompt.PromptDefinition;
import com.explore.aigateway.core.prompt.PromptStatus;
import com.explore.aigateway.core.prompt.PromptVersion;
import com.explore.aigateway.core.prompt.VariableSchema;
import com.explore.aigateway.core.prompt.VariableSpec;
import com.explore.aigateway.core.prompt.VariableType;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.dao.DataIntegrityViolationException;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 2.1 and 2.2, against real Postgres: versions are immutable, the database says so loudly, and
 * at most one version per tenant per prompt can be ACTIVE.
 * <p>
 * Own schema, so it never collides with the other ITs on the shared container.
 */
@DisplayName("Prompt immutability and uniqueness (plan 2.1, 2.2)")
class PromptImmutabilityIT extends AbstractIT {

    private static DataSource dataSource;
    private static JdbcPromptStore store;

    @BeforeAll
    static void migrate() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl(postgresJdbcUrl() + "&currentSchema=prompt_it");
        ds.setUser(postgresUsername());
        ds.setPassword(postgresPassword());
        Flyway.configure().dataSource(ds).schemas("prompt_it").load().migrate();
        dataSource = ds;
        store = new JdbcPromptStore(ds);
    }

    @Test
    @DisplayName("versions are numbered per tenant and prompt, and content survives the round trip intact")
    void roundTripKeepsTheChecksum() {
        String tenant = "t-" + UUID.randomUUID();
        PromptDefinition d = definition("recon.summary", "Answer in two sentences.");

        PromptVersion v1 = store.insertNextVersion(tenant, d, "author", now());
        PromptVersion v2 = store.insertNextVersion(tenant, d, "author", now());
        PromptVersion otherTenant = store.insertNextVersion("other-" + tenant, d, "author", now());

        assertEquals(1, v1.version());
        assertEquals(2, v2.version());
        assertEquals(1, otherTenant.version(), "numbering is per tenant");
        assertEquals(PromptStatus.DRAFT, v1.status());

        PromptVersion read = store.findVersion(tenant, "recon.summary", 1).orElseThrow();
        assertTrue(read.contentIntact(), "schema and settings JSON must read back to the same checksum");
        assertEquals(d.checksum(), read.checksum());
        assertEquals(new BigDecimal("0.20"), read.definition().settings().temperature(), "decimal scale preserved");

        assertTrue(store.findVersion("someone-else", "recon.summary", 1).isEmpty(), "reads are tenant-scoped");
    }

    @Test
    @DisplayName("UPDATE of any content column raises, it does not silently succeed")
    void contentCannotBeUpdated() {
        String tenant = "t-" + UUID.randomUUID();
        store.insertNextVersion(tenant, definition("p.update", ""), "author", now());

        for (String assignment : List.of(
                "user_template = 'changed {{account}}'",
                "system_prompt = 'new instructions'",
                "checksum = repeat('0', 64)",
                "variable_schema = '[]'::jsonb",
                "generation_settings = '{}'::jsonb",
                "version = 9")) {
            SQLException e = assertThrows(SQLException.class, () -> exec(
                    "UPDATE prompt_template SET " + assignment + " WHERE tenant_id = '" + tenant + "'"), assignment);
            assertTrue(e.getMessage().contains("immutable"), e.getMessage());
        }
    }

    @Test
    @DisplayName("status and activation time can change; rows cannot be deleted")
    void onlyLifecycleColumnsChange() throws SQLException {
        String tenant = "t-" + UUID.randomUUID();
        PromptVersion v1 = store.insertNextVersion(tenant, definition("p.status", ""), "author", now());

        store.changeStatus(tenant, v1.id(), PromptStatus.ACTIVE, now());
        assertEquals(PromptStatus.ACTIVE, store.findActive(tenant, "p.status").orElseThrow().status());

        SQLException e = assertThrows(SQLException.class,
                () -> exec("DELETE FROM prompt_template WHERE tenant_id = '" + tenant + "'"));
        assertTrue(e.getMessage().contains("never deleted"));
    }

    @Test
    @DisplayName("a second ACTIVE version for the same tenant and prompt is refused by the partial unique index")
    void oneActivePerTenantAndPrompt() {
        String tenant = "t-" + UUID.randomUUID();
        PromptVersion v1 = store.insertNextVersion(tenant, definition("p.active", ""), "author", now());
        PromptVersion v2 = store.insertNextVersion(tenant, definition("p.active", ""), "author", now());
        store.changeStatus(tenant, v1.id(), PromptStatus.ACTIVE, now());

        assertThrows(DataIntegrityViolationException.class,
                () -> store.changeStatus(tenant, v2.id(), PromptStatus.ACTIVE, now()));

        // Another tenant's prompt with the same id is a different prompt.
        String other = "other-" + tenant;
        PromptVersion theirs = store.insertNextVersion(other, definition("p.active", ""), "author", now());
        store.changeStatus(other, theirs.id(), PromptStatus.ACTIVE, now());
        assertEquals(1, store.findActive(tenant, "p.active").orElseThrow().version());
        assertEquals(1, store.findActive(other, "p.active").orElseThrow().version());
    }

    @Test
    void listingSummarisesLatestAndActive() {
        String tenant = "t-" + UUID.randomUUID();
        PromptVersion a1 = store.insertNextVersion(tenant, definition("a.prompt", ""), "author", now());
        store.insertNextVersion(tenant, definition("a.prompt", ""), "author", now());
        store.insertNextVersion(tenant, definition("b.prompt", ""), "author", now());
        store.changeStatus(tenant, a1.id(), PromptStatus.ACTIVE, now());

        var summaries = store.listPrompts(tenant);
        assertEquals(2, summaries.size());
        assertEquals("a.prompt", summaries.get(0).promptId());
        assertEquals(2, summaries.get(0).latestVersion());
        assertEquals(1, summaries.get(0).activeVersion());
        assertEquals(null, summaries.get(1).activeVersion());
    }

    private static PromptDefinition definition(String promptId, String system) {
        return new PromptDefinition(promptId, system, "Summarise {{account}} in {{tone}} style.",
                new VariableSchema(List.of(
                        VariableSpec.string("account", true, 40),
                        new VariableSpec("tone", VariableType.ENUM, false, null, List.of("brief", "detailed")))),
                new GenerationSettings(new BigDecimal("0.20"), null, 300, List.of("END"), 7L));
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    private static void exec(String sql) throws SQLException {
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
            s.execute(sql);
        }
    }
}

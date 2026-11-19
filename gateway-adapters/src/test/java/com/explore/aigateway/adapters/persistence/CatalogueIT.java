// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.persistence;

import com.explore.aigateway.adapters.persistence.catalogue.JdbcModelCatalogue;
import com.explore.aigateway.adapters.support.AbstractIT;
import com.explore.aigateway.core.catalogue.ModelDescriptor;
import com.explore.aigateway.core.catalogue.ModelLifecycle;
import com.explore.aigateway.core.pricing.PriceEntry;
import com.explore.aigateway.core.provider.Capability;
import com.explore.aigateway.core.provider.ProviderId;
import com.explore.aigateway.core.sensitivity.DataSensitivity;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Plan 3.2 against real Postgres: the seeded catalogue reads back, and prices cannot be edited. */
@DisplayName("Catalogue and price list in Postgres (plan 3.2)")
class CatalogueIT extends AbstractIT {

    private static DataSource dataSource;
    private static JdbcModelCatalogue catalogue;

    @BeforeAll
    static void migrate() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl(postgresJdbcUrl() + "&currentSchema=catalogue_it");
        ds.setUser(postgresUsername());
        ds.setPassword(postgresPassword());
        Flyway.configure().dataSource(ds).schemas("catalogue_it").load().migrate();
        dataSource = ds;
        catalogue = new JdbcModelCatalogue(ds);
    }

    @Test
    @DisplayName("seeded models and prices read back with capabilities, limits and provenance")
    void seededRowsReadBack() {
        ModelDescriptor m = catalogue.findModel("openai-gpt-4o-mini").orElseThrow();
        assertEquals(ProviderId.OPENAI, m.provider());
        assertEquals("gpt-4o-mini", m.providerModelId());
        assertEquals(java.util.Set.of(Capability.CHAT, Capability.STREAMING, Capability.TOOL_CALLING), m.capabilities(),
                "V7 added STREAMING when the OpenAI adapter learned to stream; V14 TOOL_CALLING (D1.3.1)");
        assertEquals(ModelLifecycle.ACTIVE, m.lifecycle());
        assertEquals("o200k_base", m.tokenEncoding());

        PriceEntry p = catalogue.priceInForce("openai-gpt-4o-mini", "global", Instant.now()).orElseThrow();
        assertEquals("openai-list-2024-07", p.pricingVersion());
        assertEquals(0, new BigDecimal("0.00015").compareTo(p.inputPer1k()));
        assertEquals(0, new BigDecimal("0.000075").compareTo(p.cachedInputPer1k()));

        assertTrue(catalogue.priceInForce("openai-gpt-4o-mini", "global", Instant.parse("2024-01-01T00:00:00Z"))
                .isEmpty(), "no price before the entry took effect");
        assertTrue(catalogue.priceInForce("openai-gpt-4o-mini", "eu", Instant.now()).isEmpty(), "region matters");
    }

    @Test
    @DisplayName("a newer price version takes over from its effective date; the old one stays")
    void newVersionTakesOver() throws SQLException {
        exec("""
                INSERT INTO price_entry (id, model_key, pricing_version, region, input_per_1k, output_per_1k,
                                         effective_from)
                VALUES (gen_random_uuid(), 'stub-echo-b', 'stub-1', 'local', 0.001, 0.002, '2026-06-01T00:00:00Z')
                """);
        assertEquals("stub-0", catalogue.priceInForce("stub-echo-b", "local",
                Instant.parse("2026-05-31T00:00:00Z")).orElseThrow().pricingVersion());
        assertEquals("stub-1", catalogue.priceInForce("stub-echo-b", "local",
                Instant.parse("2026-06-02T00:00:00Z")).orElseThrow().pricingVersion());
    }

    @Test
    @DisplayName("price rows cannot be updated or deleted; the database raises")
    void pricesAreImmutable() {
        SQLException update = assertThrows(SQLException.class,
                () -> exec("UPDATE price_entry SET input_per_1k = 0 WHERE model_key = 'openai-gpt-4o-mini'"));
        assertTrue(update.getMessage().contains("immutable"));
        assertThrows(SQLException.class, () -> exec("DELETE FROM price_entry WHERE model_key = 'stub-echo'"));
    }

    @Test
    @DisplayName("clearance (13.2): existing models are INTERNAL, only stub-private is RESTRICTED, a bad level is refused")
    void clearanceIsReadBack() {
        assertEquals(DataSensitivity.INTERNAL, catalogue.findModel("stub-echo").orElseThrow().maxSensitivity());
        assertEquals(DataSensitivity.INTERNAL, catalogue.findModel("openai-gpt-4o-mini").orElseThrow().maxSensitivity());
        ModelDescriptor privateModel = catalogue.findModel("stub-private").orElseThrow();
        assertEquals(DataSensitivity.RESTRICTED, privateModel.maxSensitivity());
        assertFalse(privateModel.fallbackEligible(), "a PUBLIC call must not fail over onto the private model");
        assertTrue(catalogue.priceInForce("stub-private", "local", Instant.now()).isPresent());
        assertThrows(SQLException.class, () -> exec(
                "UPDATE model_descriptor SET max_sensitivity = 'SECRET' WHERE model_key = 'stub-echo'"));
    }

    @Test
    @DisplayName("constraints: unknown capability, negative price and duplicate version are refused")
    void constraints() {
        assertThrows(SQLException.class, () -> exec("""
                INSERT INTO model_descriptor VALUES ('bad', 'STUB', 'bad', ARRAY['TELEPATHY'], 10, 5, 'local',
                    'ACTIVE', FALSE, 'o200k_base')
                """));
        assertThrows(SQLException.class, () -> exec("""
                INSERT INTO price_entry (id, model_key, pricing_version, region, input_per_1k, output_per_1k,
                    effective_from) VALUES (gen_random_uuid(), 'stub-echo', 'neg', 'local', -1, 0, now())
                """));
        assertThrows(SQLException.class, () -> exec("""
                INSERT INTO price_entry (id, model_key, pricing_version, region, input_per_1k, output_per_1k,
                    effective_from) VALUES (gen_random_uuid(), 'stub-echo', 'stub-0', 'local', 0, 0, now())
                """));
    }

    private static void exec(String sql) throws SQLException {
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
            s.execute(sql);
        }
    }
}

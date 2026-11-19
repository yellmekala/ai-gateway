// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.persistence.catalogue;

import com.explore.aigateway.core.catalogue.ModelCatalogue;
import com.explore.aigateway.core.catalogue.ModelDescriptor;
import com.explore.aigateway.core.catalogue.ModelLifecycle;
import com.explore.aigateway.core.pricing.PriceEntry;
import com.explore.aigateway.core.provider.Capability;
import com.explore.aigateway.core.provider.ProviderId;
import com.explore.aigateway.core.sensitivity.DataSensitivity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Catalogue and price list on plain JDBC. Read-only: the catalogue changes by migration, which is
 * reviewed and versioned like code, not through an endpoint.
 * <p>
 * Not tenant-scoped, deliberately: models and prices are platform facts, the same for every tenant.
 * Nothing here can return tenant data.
 */
@Component
public class JdbcModelCatalogue implements ModelCatalogue {

    private final JdbcClient jdbc;

    public JdbcModelCatalogue(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
    }

    @Override
    public Optional<ModelDescriptor> findModel(String modelKey) {
        return jdbc.sql("""
                        SELECT model_key, provider, provider_model_id, capabilities, context_window, max_output,
                               region, lifecycle, fallback_eligible, token_encoding, max_sensitivity
                          FROM model_descriptor
                         WHERE model_key = :key
                        """)
                .param("key", modelKey)
                .query((rs, n) -> descriptor(rs))
                .optional();
    }

    @Override
    public Optional<PriceEntry> priceInForce(String modelKey, String region, Instant at) {
        return jdbc.sql("""
                        SELECT id, model_key, pricing_version, region, input_per_1k, output_per_1k,
                               cached_input_per_1k, effective_from
                          FROM price_entry
                         WHERE model_key = :key AND region = :region AND effective_from <= :at
                         ORDER BY effective_from DESC
                         LIMIT 1
                        """)
                .param("key", modelKey)
                .param("region", region)
                .param("at", OffsetDateTime.ofInstant(at, ZoneOffset.UTC))
                .query((rs, n) -> new PriceEntry(rs.getObject("id", UUID.class), rs.getString("model_key"),
                        rs.getString("pricing_version"), rs.getString("region"), rs.getBigDecimal("input_per_1k"),
                        rs.getBigDecimal("output_per_1k"), rs.getBigDecimal("cached_input_per_1k"),
                        rs.getObject("effective_from", OffsetDateTime.class).toInstant()))
                .optional();
    }

    private static ModelDescriptor descriptor(ResultSet rs) throws SQLException {
        return new ModelDescriptor(rs.getString("model_key"), ProviderId.valueOf(rs.getString("provider")),
                rs.getString("provider_model_id"), capabilities(rs.getArray("capabilities")),
                rs.getInt("context_window"), rs.getInt("max_output"), rs.getString("region"),
                ModelLifecycle.valueOf(rs.getString("lifecycle")), rs.getBoolean("fallback_eligible"),
                rs.getString("token_encoding"), DataSensitivity.valueOf(rs.getString("max_sensitivity")));
    }

    private static Set<Capability> capabilities(Array array) throws SQLException {
        Set<Capability> caps = EnumSet.noneOf(Capability.class);
        for (Object value : (Object[]) array.getArray()) {
            caps.add(Capability.valueOf((String) value));
        }
        return caps;
    }
}

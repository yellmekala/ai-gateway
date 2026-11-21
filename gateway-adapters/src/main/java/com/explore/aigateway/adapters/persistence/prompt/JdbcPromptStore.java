// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.persistence.prompt;

import com.explore.aigateway.adapters.persistence.json.JsonColumns;
import com.explore.aigateway.core.invocation.GenerationSettings;
import com.explore.aigateway.core.prompt.ConcurrentPromptChangeException;
import com.explore.aigateway.core.prompt.PromptDefinition;
import com.explore.aigateway.core.prompt.PromptStatus;
import com.explore.aigateway.core.prompt.PromptStore;
import com.explore.aigateway.core.prompt.PromptVersion;
import com.explore.aigateway.core.prompt.VariableSchema;
import com.explore.aigateway.core.prompt.VariableSpec;
import com.explore.aigateway.core.prompt.VariableType;
import com.fasterxml.jackson.core.type.TypeReference;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Prompt registry on plain JDBC.
 * <p>
 * JDBC rather than JPA because the interesting statements are not entity-shaped: an insert that
 * picks its own version number, a {@code FOR UPDATE} over every version of a prompt, JSONB casts.
 * Written through {@link JdbcClient} on the application's {@link DataSource}, so it joins whatever
 * transaction the caller opened, including the JPA one the ledger uses.
 * <p>
 * Every statement filters on {@code tenant_id} first. There is no query by prompt id alone.
 */
@Component
public class JdbcPromptStore implements PromptStore {

    private static final String COLUMNS = """
            id, tenant_id, prompt_id, version, checksum, system_prompt, user_template,
            variable_schema::text AS variable_schema, generation_settings::text AS generation_settings,
            status, created_by, created_at, activated_at
            """;

    private final JdbcClient jdbc;

    public JdbcPromptStore(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
    }

    @Override
    public PromptVersion insertNextVersion(String tenantId, PromptDefinition definition, String createdBy,
                                           Instant createdAt) {
        UUID id = UUID.randomUUID();
        try {
            jdbc.sql("""
                            INSERT INTO prompt_template (id, tenant_id, prompt_id, version, checksum, system_prompt,
                                user_template, variable_schema, generation_settings, status, created_by, created_at)
                            SELECT :id, :tenantId, :promptId, COALESCE(MAX(version), 0) + 1, :checksum, :system,
                                   :template, CAST(:schema AS jsonb), CAST(:settings AS jsonb), 'DRAFT',
                                   :createdBy, :createdAt
                              FROM prompt_template
                             WHERE tenant_id = :tenantId AND prompt_id = :promptId
                            """)
                    .param("id", id)
                    .param("tenantId", tenantId)
                    .param("promptId", definition.promptId())
                    .param("checksum", definition.checksum())
                    .param("system", definition.systemPrompt())
                    .param("template", definition.userTemplate())
                    .param("schema", JsonColumns.write(schemaToJson(definition.variables())))
                    .param("settings", JsonColumns.write(settingsToJson(definition.settings())))
                    .param("createdBy", createdBy)
                    .param("createdAt", utc(createdAt))
                    .update();
        } catch (DuplicateKeyException e) {
            throw new ConcurrentPromptChangeException(
                    "Another version of this prompt was registered at the same moment; retry.", e);
        }
        return jdbc.sql("SELECT " + COLUMNS + " FROM prompt_template WHERE tenant_id = :tenantId AND id = :id")
                .param("tenantId", tenantId)
                .param("id", id)
                .query(ROW)
                .single();
    }

    @Override
    public Optional<PromptVersion> findVersion(String tenantId, String promptId, int version) {
        return jdbc.sql("SELECT " + COLUMNS + """
                         FROM prompt_template
                        WHERE tenant_id = :tenantId AND prompt_id = :promptId AND version = :version
                        """)
                .param("tenantId", tenantId)
                .param("promptId", promptId)
                .param("version", version)
                .query(ROW)
                .optional();
    }

    @Override
    public Optional<PromptVersion> findActive(String tenantId, String promptId) {
        return jdbc.sql("SELECT " + COLUMNS + """
                         FROM prompt_template
                        WHERE tenant_id = :tenantId AND prompt_id = :promptId AND status = 'ACTIVE'
                        """)
                .param("tenantId", tenantId)
                .param("promptId", promptId)
                .query(ROW)
                .optional();
    }

    @Override
    public List<PromptVersion> listVersions(String tenantId, String promptId) {
        return jdbc.sql("SELECT " + COLUMNS + """
                         FROM prompt_template
                        WHERE tenant_id = :tenantId AND prompt_id = :promptId
                        ORDER BY version
                        """)
                .param("tenantId", tenantId)
                .param("promptId", promptId)
                .query(ROW)
                .list();
    }

    @Override
    public List<PromptSummary> listPrompts(String tenantId) {
        return jdbc.sql("""
                        SELECT prompt_id,
                               MAX(version) AS latest_version,
                               MAX(version) FILTER (WHERE status = 'ACTIVE') AS active_version
                          FROM prompt_template
                         WHERE tenant_id = :tenantId
                         GROUP BY prompt_id
                         ORDER BY prompt_id
                        """)
                .param("tenantId", tenantId)
                .query((rs, n) -> new PromptSummary(rs.getString("prompt_id"), rs.getInt("latest_version"),
                        rs.getObject("active_version", Integer.class)))
                .list();
    }

    @Override
    public List<PromptVersion> lockVersions(String tenantId, String promptId) {
        // Locks every version, not just the active one: with no active version yet there would be
        // nothing to lock, and two first promotions would not serialise.
        return jdbc.sql("SELECT " + COLUMNS + """
                         FROM prompt_template
                        WHERE tenant_id = :tenantId AND prompt_id = :promptId
                        ORDER BY version
                          FOR UPDATE
                        """)
                .param("tenantId", tenantId)
                .param("promptId", promptId)
                .query(ROW)
                .list();
    }

    @Override
    public void changeStatus(String tenantId, UUID versionId, PromptStatus status, Instant activatedAt) {
        String sql = activatedAt == null
                ? "UPDATE prompt_template SET status = :status WHERE tenant_id = :tenantId AND id = :id"
                : "UPDATE prompt_template SET status = :status, activated_at = :activatedAt "
                + "WHERE tenant_id = :tenantId AND id = :id";
        JdbcClient.StatementSpec statement = jdbc.sql(sql)
                .param("status", status.name())
                .param("tenantId", tenantId)
                .param("id", versionId);
        if (activatedAt != null) {
            statement = statement.param("activatedAt", utc(activatedAt));
        }
        int updated = statement.update();
        if (updated != 1) {
            throw new IllegalStateException("Expected to update one prompt version, updated " + updated);
        }
    }

    @Override
    public void activate(String tenantId, UUID versionId, Instant activatedAt, UUID evalRunId) {
        // activation_eval_run keeps its old value when a rollback passes null: it records the run that
        // cleared this version the first time, which a rollback does not change.
        int updated = jdbc.sql("""
                        UPDATE prompt_template
                           SET status = 'ACTIVE', activated_at = :activatedAt,
                               activation_eval_run = COALESCE(CAST(:evalRunId AS uuid), activation_eval_run)
                         WHERE tenant_id = :tenantId AND id = :id
                        """)
                .param("activatedAt", utc(activatedAt))
                .param("evalRunId", evalRunId == null ? null : evalRunId.toString())
                .param("tenantId", tenantId)
                .param("id", versionId)
                .update();
        if (updated != 1) {
            throw new IllegalStateException("Expected to activate one prompt version, updated " + updated);
        }
    }

    // ---- mapping -------------------------------------------------------------------------------

    private static final RowMapper<PromptVersion> ROW = JdbcPromptStore::map;

    private static PromptVersion map(ResultSet rs, int rowNum) throws SQLException {
        PromptDefinition definition = new PromptDefinition(
                rs.getString("prompt_id"),
                rs.getString("system_prompt"),
                rs.getString("user_template"),
                schemaFromJson(rs.getString("variable_schema")),
                settingsFromJson(rs.getString("generation_settings")));
        OffsetDateTime activated = rs.getObject("activated_at", OffsetDateTime.class);
        return new PromptVersion(
                rs.getObject("id", UUID.class),
                rs.getString("tenant_id"),
                rs.getInt("version"),
                rs.getString("checksum"),
                definition,
                PromptStatus.valueOf(rs.getString("status")),
                rs.getString("created_by"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                activated == null ? null : activated.toInstant());
    }

    static List<Map<String, Object>> schemaToJson(VariableSchema schema) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (VariableSpec spec : schema.variables()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", spec.name());
            m.put("type", spec.type().name());
            m.put("required", spec.required());
            m.put("maxLength", spec.maxLength());
            m.put("allowedValues", spec.allowedValues());
            out.add(m);
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    static VariableSchema schemaFromJson(String json) {
        List<Map<String, Object>> raw = JsonColumns.read(json, new TypeReference<>() {
        });
        List<VariableSpec> specs = new ArrayList<>();
        for (Map<String, Object> m : raw) {
            Number maxLength = (Number) m.get("maxLength");
            specs.add(new VariableSpec((String) m.get("name"), VariableType.valueOf((String) m.get("type")),
                    Boolean.TRUE.equals(m.get("required")), maxLength == null ? null : maxLength.intValue(),
                    (List<String>) m.get("allowedValues")));
        }
        return new VariableSchema(specs);
    }

    static Map<String, Object> settingsToJson(GenerationSettings s) {
        Map<String, Object> m = new LinkedHashMap<>();
        // Decimals as strings: the checksum is computed over the BigDecimal, and a JSON number read
        // back through a double could come back with different digits.
        m.put("temperature", s.temperature() == null ? null : s.temperature().toPlainString());
        m.put("topP", s.topP() == null ? null : s.topP().toPlainString());
        m.put("maxOutputTokens", s.maxOutputTokens());
        m.put("stopSequences", s.stopSequences());
        m.put("seed", s.seed());
        return m;
    }

    @SuppressWarnings("unchecked")
    static GenerationSettings settingsFromJson(String json) {
        Map<String, Object> m = JsonColumns.readMap(json);
        Number maxTokens = (Number) m.get("maxOutputTokens");
        Number seed = (Number) m.get("seed");
        return new GenerationSettings(
                m.get("temperature") == null ? null : new BigDecimal((String) m.get("temperature")),
                m.get("topP") == null ? null : new BigDecimal((String) m.get("topP")),
                maxTokens == null ? null : maxTokens.intValue(),
                (List<String>) m.get("stopSequences"),
                seed == null ? null : seed.longValue());
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}

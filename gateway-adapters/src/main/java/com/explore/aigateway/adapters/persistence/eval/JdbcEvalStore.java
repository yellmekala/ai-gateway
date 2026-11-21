// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.persistence.eval;

import com.explore.aigateway.adapters.persistence.json.JsonColumns;
import com.explore.aigateway.core.eval.AssertionSpec;
import com.explore.aigateway.core.eval.AssertionType;
import com.explore.aigateway.core.eval.EvalCase;
import com.explore.aigateway.core.eval.EvalDataset;
import com.explore.aigateway.core.eval.EvalRun;
import com.explore.aigateway.core.eval.EvalScoring;
import com.explore.aigateway.core.eval.EvalStore;
import com.fasterxml.jackson.core.type.TypeReference;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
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
 * Datasets and runs on plain JDBC. Every statement filters on {@code tenant_id} first. Insert-only: the
 * V6 triggers refuse updates and deletes, and nothing here issues one.
 */
@Component
public class JdbcEvalStore implements EvalStore {

    private final JdbcClient jdbc;

    public JdbcEvalStore(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
    }

    @Override
    public void insertDataset(String tenantId, EvalDataset dataset, String createdBy, Instant now) {
        try {
            for (EvalCase c : dataset.cases()) {
                jdbc.sql("""
                                INSERT INTO eval_case (id, tenant_id, prompt_id, dataset_version, case_key, input_payload,
                                    assertion_type, assertion_spec, weight, created_by, created_at)
                                VALUES (:id, :tenantId, :promptId, :version, :caseKey, CAST(:input AS jsonb),
                                    :type, CAST(:spec AS jsonb), :weight, :createdBy, :createdAt)
                                """)
                        .param("id", UUID.randomUUID())
                        .param("tenantId", tenantId)
                        .param("promptId", dataset.promptId())
                        .param("version", dataset.datasetVersion())
                        .param("caseKey", c.caseKey())
                        .param("input", JsonColumns.write(c.variables()))
                        .param("type", c.assertion().type().name())
                        .param("spec", JsonColumns.write(specToJson(c.assertion())))
                        .param("weight", c.weight())
                        .param("createdBy", createdBy)
                        .param("createdAt", utc(now))
                        .update();
            }
        } catch (DuplicateKeyException e) {
            throw new DatasetExistsException(dataset.promptId(), dataset.datasetVersion());
        }
    }

    @Override
    public Optional<EvalDataset> findDataset(String tenantId, String promptId, int datasetVersion) {
        List<EvalCase> cases = jdbc.sql("""
                        SELECT case_key, input_payload::text AS input_payload, assertion_spec::text AS assertion_spec,
                               weight
                          FROM eval_case
                         WHERE tenant_id = :tenantId AND prompt_id = :promptId AND dataset_version = :version
                         ORDER BY case_key
                        """)
                .param("tenantId", tenantId)
                .param("promptId", promptId)
                .param("version", datasetVersion)
                .query((rs, n) -> new EvalCase(rs.getString("case_key"), stringMap(rs.getString("input_payload")),
                        specFromJson(rs.getString("assertion_spec")), rs.getBigDecimal("weight")))
                .list();
        return cases.isEmpty() ? Optional.empty() : Optional.of(new EvalDataset(promptId, datasetVersion, cases));
    }

    @Override
    public List<Integer> datasetVersions(String tenantId, String promptId) {
        return jdbc.sql("""
                        SELECT DISTINCT dataset_version FROM eval_case
                         WHERE tenant_id = :tenantId AND prompt_id = :promptId ORDER BY dataset_version
                        """)
                .param("tenantId", tenantId)
                .param("promptId", promptId)
                .query(Integer.class)
                .list();
    }

    @Override
    public void insertRun(EvalRun run) {
        jdbc.sql("""
                        INSERT INTO eval_run (id, tenant_id, prompt_id, candidate_version, candidate_checksum,
                            dataset_version, pinned_settings, passed, failed, score_pct, threshold_pct,
                            promotion_allowed, failing_cases, ran_by, ran_at)
                        VALUES (:id, :tenantId, :promptId, :candidateVersion, :checksum, :datasetVersion,
                            CAST(:pinned AS jsonb), :passed, :failed, :score, :threshold, :allowed,
                            CAST(:failing AS jsonb), :ranBy, :ranAt)
                        """)
                .param("id", run.id())
                .param("tenantId", run.tenantId())
                .param("promptId", run.promptId())
                .param("candidateVersion", run.candidateVersion())
                .param("checksum", run.candidateChecksum())
                .param("datasetVersion", run.datasetVersion())
                .param("pinned", JsonColumns.write(run.pinnedSettings()))
                .param("passed", run.passed())
                .param("failed", run.failed())
                .param("score", run.scorePct())
                .param("threshold", run.thresholdPct())
                .param("allowed", run.promotionAllowed())
                .param("failing", JsonColumns.write(failingToJson(run.failingCases())))
                .param("ranBy", run.ranBy())
                .param("ranAt", utc(run.ranAt()))
                .update();
    }

    private static final String RUN_COLUMNS = """
            id, tenant_id, prompt_id, candidate_version, candidate_checksum, dataset_version,
            pinned_settings::text AS pinned_settings, passed, failed, score_pct, threshold_pct, promotion_allowed,
            failing_cases::text AS failing_cases, ran_by, ran_at
            """;

    @Override
    public Optional<EvalRun> findRun(String tenantId, UUID runId) {
        return jdbc.sql("SELECT " + RUN_COLUMNS + " FROM eval_run WHERE tenant_id = :tenantId AND id = :id")
                .param("tenantId", tenantId)
                .param("id", runId)
                .query(JdbcEvalStore::mapRun)
                .optional();
    }

    @Override
    public List<EvalRun> runsFor(String tenantId, String promptId, int candidateVersion) {
        return jdbc.sql("SELECT " + RUN_COLUMNS + """
                         FROM eval_run
                        WHERE tenant_id = :tenantId AND prompt_id = :promptId AND candidate_version = :version
                        ORDER BY ran_at DESC
                        """)
                .param("tenantId", tenantId)
                .param("promptId", promptId)
                .param("version", candidateVersion)
                .query(JdbcEvalStore::mapRun)
                .list();
    }

    // ---- mapping -------------------------------------------------------------------------------

    private static EvalRun mapRun(ResultSet rs, int n) throws SQLException {
        List<Map<String, String>> failing = JsonColumns.read(rs.getString("failing_cases"),
                new TypeReference<List<Map<String, String>>>() {
                });
        List<EvalScoring.FailingCase> cases = new ArrayList<>();
        for (Map<String, String> f : failing) {
            cases.add(new EvalScoring.FailingCase(f.get("caseKey"), f.get("assertionType"), f.get("reason")));
        }
        return new EvalRun(rs.getObject("id", UUID.class), rs.getString("tenant_id"), rs.getString("prompt_id"),
                rs.getInt("candidate_version"), rs.getString("candidate_checksum"), rs.getInt("dataset_version"),
                JsonColumns.readMap(rs.getString("pinned_settings")), rs.getInt("passed"), rs.getInt("failed"),
                rs.getBigDecimal("score_pct"), rs.getBigDecimal("threshold_pct"), rs.getBoolean("promotion_allowed"),
                cases, rs.getString("ran_by"), rs.getObject("ran_at", OffsetDateTime.class).toInstant());
    }

    private static List<Map<String, String>> failingToJson(List<EvalScoring.FailingCase> cases) {
        List<Map<String, String>> out = new ArrayList<>();
        for (EvalScoring.FailingCase c : cases) {
            Map<String, String> m = new LinkedHashMap<>();
            m.put("caseKey", c.caseKey());
            m.put("assertionType", c.assertionType());
            m.put("reason", c.reason());
            out.add(m);
        }
        return out;
    }

    private static Map<String, Object> specToJson(AssertionSpec spec) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", spec.type().name());
        if (spec.value() != null) {
            m.put("value", spec.value());
        }
        if (spec.number() != null) {
            m.put("number", spec.number());
        }
        m.put("ignoreCase", spec.ignoreCase());
        if (!spec.values().isEmpty()) {
            m.put("values", spec.values());
        }
        return m;
    }

    private static AssertionSpec specFromJson(String json) {
        Map<String, Object> m = JsonColumns.readMap(json);
        @SuppressWarnings("unchecked")
        List<String> values = (List<String>) m.get("values");
        Number number = (Number) m.get("number");
        return new AssertionSpec(AssertionType.valueOf((String) m.get("type")), (String) m.get("value"),
                number == null ? null : number.intValue(), Boolean.TRUE.equals(m.get("ignoreCase")), values);
    }

    private static Map<String, String> stringMap(String json) {
        return JsonColumns.read(json, new TypeReference<Map<String, String>>() {
        });
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}

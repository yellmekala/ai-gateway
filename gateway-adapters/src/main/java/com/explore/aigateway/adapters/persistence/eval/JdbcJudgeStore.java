// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.persistence.eval;

import com.explore.aigateway.adapters.persistence.json.JsonColumns;
import com.explore.aigateway.core.eval.judge.JudgeRun;
import com.explore.aigateway.core.eval.judge.JudgeScoring;
import com.explore.aigateway.core.eval.judge.JudgeStore;
import com.explore.aigateway.core.eval.judge.JudgeVerdict;
import com.fasterxml.jackson.core.type.TypeReference;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Judge records on plain JDBC (Phase 14.1). Tenant first in every statement; insert-only (V12 trigger).
 * The JSON column holds case keys, integer scores and reason codes only.
 */
@Component
public class JdbcJudgeStore implements JudgeStore {

    private final JdbcClient jdbc;

    public JdbcJudgeStore(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
    }

    @Override
    public void insert(JudgeRun run) {
        jdbc.sql("""
                        INSERT INTO eval_judge_score (id, tenant_id, eval_run_id, rubric_id, rubric_version, judged,
                            not_scored, advisory_score_pct, judge_cost_usd, cases, ran_by, ran_at)
                        VALUES (:id, :tenantId, :evalRunId, :rubricId, :rubricVersion, :judged, :notScored, :score,
                            :cost, CAST(:cases AS jsonb), :ranBy, :ranAt)
                        """)
                .param("id", run.id())
                .param("tenantId", run.tenantId())
                .param("evalRunId", run.evalRunId())
                .param("rubricId", run.rubricId())
                .param("rubricVersion", run.rubricVersion())
                .param("judged", run.judged())
                .param("notScored", run.notScored())
                .param("score", run.advisoryScorePct())
                .param("cost", run.judgeCostUsd())
                .param("cases", JsonColumns.write(casesToJson(run.cases())))
                .param("ranBy", run.ranBy())
                .param("ranAt", run.ranAt().atOffset(ZoneOffset.UTC))
                .update();
    }

    @Override
    public Optional<JudgeRun> findForEvalRun(String tenantId, UUID evalRunId) {
        return jdbc.sql("""
                        SELECT id, tenant_id, eval_run_id, rubric_id, rubric_version, judged, not_scored,
                               advisory_score_pct, judge_cost_usd, cases::text AS cases, ran_by, ran_at
                          FROM eval_judge_score
                         WHERE tenant_id = :tenantId AND eval_run_id = :evalRunId
                        """)
                .param("tenantId", tenantId)
                .param("evalRunId", evalRunId)
                .query(JdbcJudgeStore::map)
                .optional();
    }

    private static JudgeRun map(ResultSet rs, int n) throws SQLException {
        List<Map<String, Object>> raw = JsonColumns.read(rs.getString("cases"),
                new TypeReference<List<Map<String, Object>>>() {
                });
        List<JudgeScoring.CaseJudgement> cases = new ArrayList<>();
        for (Map<String, Object> c : raw) {
            JudgeVerdict verdict;
            if (c.get("scores") instanceof Map<?, ?> scores) {
                Map<String, Integer> s = new LinkedHashMap<>();
                scores.forEach((k, v) -> s.put((String) k, ((Number) v).intValue()));
                verdict = new JudgeVerdict.Scored(s);
            } else {
                verdict = new JudgeVerdict.NotScored((String) c.get("reason"));
            }
            cases.add(new JudgeScoring.CaseJudgement((String) c.get("caseKey"), verdict));
        }
        return new JudgeRun(rs.getObject("id", UUID.class), rs.getString("tenant_id"),
                rs.getObject("eval_run_id", UUID.class), rs.getString("rubric_id"), rs.getInt("rubric_version"),
                rs.getInt("judged"), rs.getInt("not_scored"), rs.getBigDecimal("advisory_score_pct"),
                rs.getBigDecimal("judge_cost_usd"), cases, rs.getString("ran_by"),
                rs.getObject("ran_at", OffsetDateTime.class).toInstant());
    }

    private static List<Map<String, Object>> casesToJson(List<JudgeScoring.CaseJudgement> cases) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (JudgeScoring.CaseJudgement c : cases) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("caseKey", c.caseKey());
            switch (c.verdict()) {
                case JudgeVerdict.Scored s -> m.put("scores", new java.util.TreeMap<>(s.scores()));
                case JudgeVerdict.NotScored ns -> m.put("reason", ns.reason());
            }
            out.add(m);
        }
        return out;
    }
}

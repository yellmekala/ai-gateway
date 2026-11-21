// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.persistence.agent;

import com.explore.aigateway.core.tools.AgentRunLimits;
import com.explore.aigateway.core.tools.AgentRunStore;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;

/**
 * Agent run counters on plain JDBC (D1.3.1, ADR-24). Every statement is tenant-scoped.
 * <p>
 * A step is admitted by one statement: insert the run at one step, or add a step to it only while it is under both
 * limits. Two concurrent steps of the same run serialise on the row, so the step limit is never exceeded. The token
 * count can pass its limit by the last admitted step's usage, because usage is known only after the call; the next
 * step is then refused.
 */
@Component
public class JdbcAgentRunStore implements AgentRunStore {

    private final JdbcClient jdbc;

    public JdbcAgentRunStore(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
    }

    @Override
    public Admission admitStep(String tenantId, String agentRunId, AgentRunLimits limits, Instant now) {
        Optional<RunUsage> admitted = jdbc.sql("""
                        INSERT INTO agent_run_usage (tenant_id, agent_run_id, steps, tokens, created_at, updated_at)
                        VALUES (:tenant, :run, 1, 0, :now, :now)
                        ON CONFLICT (tenant_id, agent_run_id) DO UPDATE
                           SET steps = agent_run_usage.steps + 1, updated_at = :now
                         WHERE agent_run_usage.steps < :maxSteps AND agent_run_usage.tokens < :maxTokens
                        RETURNING steps, tokens
                        """)
                .param("tenant", tenantId)
                .param("run", agentRunId)
                .param("now", utc(now))
                .param("maxSteps", limits.maxSteps())
                .param("maxTokens", limits.maxTokens())
                .query((rs, n) -> new RunUsage(rs.getInt("steps"), rs.getLong("tokens")))
                .optional();
        if (admitted.isPresent()) {
            return new Admission.Admitted(admitted.get());
        }
        RunUsage current = jdbc.sql("""
                        SELECT steps, tokens FROM agent_run_usage WHERE tenant_id = :tenant AND agent_run_id = :run
                        """)
                .param("tenant", tenantId)
                .param("run", agentRunId)
                .query((rs, n) -> new RunUsage(rs.getInt("steps"), rs.getLong("tokens")))
                .single();
        return new Admission.Refused(current, current.steps() >= limits.maxSteps() ? "STEPS" : "TOKENS");
    }

    @Override
    public void returnStep(String tenantId, String agentRunId, Instant now) {
        jdbc.sql("""
                        UPDATE agent_run_usage SET steps = GREATEST(steps - 1, 0), updated_at = :now
                         WHERE tenant_id = :tenant AND agent_run_id = :run
                        """)
                .param("tenant", tenantId)
                .param("run", agentRunId)
                .param("now", utc(now))
                .update();
    }

    @Override
    public void addTokens(String tenantId, String agentRunId, long tokens, Instant now) {
        jdbc.sql("""
                        INSERT INTO agent_run_usage (tenant_id, agent_run_id, steps, tokens, created_at, updated_at)
                        VALUES (:tenant, :run, 0, :tokens, :now, :now)
                        ON CONFLICT (tenant_id, agent_run_id) DO UPDATE
                           SET tokens = agent_run_usage.tokens + :tokens, updated_at = :now
                        """)
                .param("tenant", tenantId)
                .param("run", agentRunId)
                .param("tokens", Math.max(0, tokens))
                .param("now", utc(now))
                .update();
    }

    private static OffsetDateTime utc(Instant at) {
        return OffsetDateTime.ofInstant(at, ZoneOffset.UTC);
    }
}

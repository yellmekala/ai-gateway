// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.persistence.ledger;

import com.explore.aigateway.core.invocation.ExecutionCertainty;
import com.explore.aigateway.core.invocation.InvocationStatus;
import com.explore.aigateway.core.invocation.TaskClass;
import com.explore.aigateway.core.ledger.LedgerSearch;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

/**
 * Keyset-paged ledger reads. The tenant, the time range and the status list are bind parameters; the range lets the
 * planner prune partitions and use {@code idx_ledger_tenant_time} or {@code idx_ledger_status}. One extra row is
 * fetched to learn whether there is a next page, so the cursor is never offered when it would lead nowhere.
 */
@Component
public class JdbcLedgerSearch implements LedgerSearch {

    private final JdbcClient jdbc;

    public JdbcLedgerSearch(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
    }

    @Override
    public Page search(Query q) {
        StringBuilder sql = new StringBuilder("""
                SELECT id, correlation_id, task_class, status, model_key, provider, input_tokens, output_tokens,
                       actual_cost_usd, execution_certainty, cache_tier, is_fallback, gateway_latency_ms, created_at
                  FROM invocation_ledger
                 WHERE tenant_id = :tenantId
                   AND created_at >= :from AND created_at < :to
                """);
        if (!q.statuses().isEmpty()) {
            sql.append("   AND status IN (:statuses)\n");
        }
        if (q.after() != null) {
            sql.append("   AND (created_at, id) < (:afterAt, :afterId)\n");
        }
        sql.append(" ORDER BY created_at DESC, id DESC LIMIT :limit");

        JdbcClient.StatementSpec spec = jdbc.sql(sql.toString())
                .param("tenantId", q.tenantId())
                .param("from", q.from().atOffset(ZoneOffset.UTC))
                .param("to", q.to().atOffset(ZoneOffset.UTC))
                .param("limit", q.limit() + 1);
        if (!q.statuses().isEmpty()) {
            spec = spec.param("statuses", q.statuses().stream().map(Enum::name).toList());
        }
        if (q.after() != null) {
            spec = spec.param("afterAt", q.after().createdAt().atOffset(ZoneOffset.UTC))
                    .param("afterId", q.after().id());
        }
        List<Row> rows = new ArrayList<>(spec.query((rs, n) -> new Row(
                rs.getObject("id", java.util.UUID.class),
                rs.getObject("correlation_id", java.util.UUID.class),
                TaskClass.valueOf(rs.getString("task_class")),
                InvocationStatus.valueOf(rs.getString("status")),
                rs.getString("model_key"),
                rs.getString("provider"),
                (Integer) rs.getObject("input_tokens"),
                (Integer) rs.getObject("output_tokens"),
                rs.getBigDecimal("actual_cost_usd"),
                ExecutionCertainty.valueOf(rs.getString("execution_certainty")),
                rs.getString("cache_tier"),
                rs.getBoolean("is_fallback"),
                rs.getInt("gateway_latency_ms"),
                rs.getTimestamp("created_at").toInstant())).list());
        Cursor next = null;
        if (rows.size() > q.limit()) {
            rows.remove(rows.size() - 1);
            Row last = rows.get(rows.size() - 1);
            next = new Cursor(last.createdAt(), last.id());
        }
        return new Page(rows, next);
    }

}

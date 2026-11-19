// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.persistence.audit;

import com.explore.aigateway.adapters.persistence.json.JsonColumns;
import com.explore.aigateway.core.audit.AuditQuery;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

/** Tenant-scoped, bounded reads of {@code audit_event} and {@code security_audit}. The tenant is in every WHERE. */
@Component
public class JdbcAuditQuery implements AuditQuery {

    private final JdbcClient jdbc;

    public JdbcAuditQuery(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
    }

    @Override
    public List<AuditRecord> auditEvents(Window w) {
        return jdbc.sql("""
                        SELECT id, actor, action, target_type, target_id, details::text AS details, created_at
                        FROM audit_event
                        WHERE tenant_id = :tenantId AND created_at >= :from AND created_at < :to
                        ORDER BY created_at DESC, id
                        LIMIT :limit
                        """)
                .param("tenantId", w.tenantId())
                .param("from", w.from().atOffset(ZoneOffset.UTC))
                .param("to", w.to().atOffset(ZoneOffset.UTC))
                .param("limit", w.limit())
                .query((rs, n) -> new AuditRecord(rs.getObject("id", UUID.class), rs.getString("actor"),
                        rs.getString("action"), rs.getString("target_type"), rs.getString("target_id"),
                        JsonColumns.readMap(rs.getString("details")),
                        rs.getTimestamp("created_at").toInstant()))
                .list();
    }

    @Override
    public List<PolicyDecision> policyDecisions(Window w) {
        return jdbc.sql("""
                        SELECT id, subject, correlation_id, detector_type, match_count, risk_score, action, created_at
                        FROM security_audit
                        WHERE tenant_id = :tenantId AND created_at >= :from AND created_at < :to
                        ORDER BY created_at DESC, id
                        LIMIT :limit
                        """)
                .param("tenantId", w.tenantId())
                .param("from", w.from().atOffset(ZoneOffset.UTC))
                .param("to", w.to().atOffset(ZoneOffset.UTC))
                .param("limit", w.limit())
                .query((rs, n) -> new PolicyDecision(rs.getObject("id", UUID.class), rs.getString("subject"),
                        rs.getObject("correlation_id", UUID.class), rs.getString("detector_type"),
                        rs.getInt("match_count"), rs.getBigDecimal("risk_score"), rs.getString("action"),
                        rs.getTimestamp("created_at").toInstant()))
                .list();
    }
}

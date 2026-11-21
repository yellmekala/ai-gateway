// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.persistence.audit;

import com.explore.aigateway.core.security.SecurityAuditEntry;
import com.explore.aigateway.core.security.SecurityAuditStore;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.time.ZoneOffset;

/** Plain JDBC so it joins the caller's transaction: the audit row and the ledger row commit together. */
@Component
public class JdbcSecurityAuditStore implements SecurityAuditStore {

    private final JdbcClient jdbc;

    public JdbcSecurityAuditStore(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
    }

    @Override
    public void append(SecurityAuditEntry e) {
        jdbc.sql("""
                        INSERT INTO security_audit (id, tenant_id, subject, correlation_id, detector_type,
                                                    match_count, risk_score, action, created_at)
                        VALUES (:id, :tenantId, :subject, :correlationId, :type, :count, :score, :action, :createdAt)
                        """)
                .param("id", e.id())
                .param("tenantId", e.tenantId())
                .param("subject", e.subject())
                .param("correlationId", e.correlationId())
                .param("type", e.detectorType())
                .param("count", e.matchCount())
                .param("score", e.riskScore())
                .param("action", e.action())
                .param("createdAt", e.createdAt().atOffset(ZoneOffset.UTC))
                .update();
    }
}

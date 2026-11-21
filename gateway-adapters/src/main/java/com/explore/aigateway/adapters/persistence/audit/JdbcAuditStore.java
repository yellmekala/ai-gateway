// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.persistence.audit;

import com.explore.aigateway.adapters.persistence.json.JsonColumns;
import com.explore.aigateway.core.audit.AuditEvent;
import com.explore.aigateway.core.audit.AuditStore;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.time.ZoneOffset;

@Component
public class JdbcAuditStore implements AuditStore {

    private final JdbcClient jdbc;

    public JdbcAuditStore(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
    }

    @Override
    public void append(AuditEvent event) {
        jdbc.sql("""
                        INSERT INTO audit_event (id, tenant_id, actor, action, target_type, target_id, details, created_at)
                        VALUES (:id, :tenantId, :actor, :action, :targetType, :targetId, CAST(:details AS jsonb), :createdAt)
                        """)
                .param("id", event.id())
                .param("tenantId", event.tenantId())
                .param("actor", event.actor())
                .param("action", event.action().name())
                .param("targetType", event.targetType())
                .param("targetId", event.targetId())
                .param("details", JsonColumns.write(event.details()))
                .param("createdAt", event.createdAt().atOffset(ZoneOffset.UTC))
                .update();
    }
}

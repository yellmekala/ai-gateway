// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.persistence.outbox;

import com.explore.aigateway.adapters.persistence.json.JsonColumns;
import com.explore.aigateway.core.outbox.OutboxEvent;
import com.explore.aigateway.core.outbox.OutboxStore;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Types;
import java.time.ZoneOffset;

/**
 * Inserts outbox rows in the caller's transaction. That is the whole point of an outbox: if the
 * transaction that writes the ledger row rolls back, its event rolls back with it, and if it
 * commits, the event is durable before anyone could ask whether it was sent.
 */
@Component
public class JdbcOutboxStore implements OutboxStore {

    private final JdbcClient jdbc;

    public JdbcOutboxStore(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
    }

    @Override
    public void append(OutboxEvent event) {
        jdbc.sql("""
                        INSERT INTO outbox_event (id, tenant_id, aggregate_type, aggregate_id, topic, event_type,
                            schema_version, correlation_id, payload, created_at)
                        VALUES (:id, :tenantId, :aggregateType, :aggregateId, :topic, :eventType,
                            :schemaVersion, :correlationId, CAST(:payload AS jsonb), :createdAt)
                        """)
                .param("id", event.id())
                .param("tenantId", event.tenantId())
                .param("aggregateType", event.aggregateType())
                .param("aggregateId", event.aggregateId())
                .param("topic", event.topic())
                .param("eventType", event.eventType())
                .param("schemaVersion", event.schemaVersion())
                .param("correlationId", event.correlationId(), Types.OTHER)
                .param("payload", JsonColumns.write(event.payload()))
                .param("createdAt", event.createdAt().atOffset(ZoneOffset.UTC))
                .update();
    }
}

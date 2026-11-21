// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.persistence.outbox;

import com.explore.aigateway.adapters.persistence.json.JsonColumns;
import com.explore.aigateway.core.outbox.OutboxEvent;
import com.explore.aigateway.core.outbox.OutboxRelayStore;
import com.explore.aigateway.core.outbox.PublishOutcome;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * The relay's side of {@code outbox_event} (FLOWS.md flow 8, plan 8.1).
 * <p>
 * <b>The lock is held across the publish.</b> Claim, publish, mark and commit happen in one transaction, so the
 * row lock lasts as long as the broker takes to acknowledge, bounded by the publisher's send timeout. That is a
 * deliberate trade: a lease column would release the lock sooner but add a second way for two relays to own
 * one row. The rule against holding locks across a <em>provider</em> call is untouched: no request path waits
 * on these rows, because the request path only inserts them.
 * <p>
 * {@code last_error} only ever holds an error class name or a policy code. Kafka exception messages can quote
 * record content, so they are not stored.
 */
@Component
public class JdbcOutboxRelayStore implements OutboxRelayStore {

    private static final int MAX_ERROR_LENGTH = 200;

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final Clock clock;

    public JdbcOutboxRelayStore(DataSource dataSource, PlatformTransactionManager transactionManager, Clock clock) {
        this.jdbc = JdbcClient.create(dataSource);
        this.tx = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    @Override
    public BatchResult relayBatch(int limit, int poisonThreshold,
                                  Function<List<OutboxEvent>, Map<UUID, PublishOutcome>> work) {
        BatchResult result = tx.execute(status -> {
            List<OutboxEvent> claimed = jdbc.sql("""
                            SELECT id, tenant_id, aggregate_type, aggregate_id, topic, event_type, schema_version,
                                   correlation_id, payload::text AS payload, created_at
                              FROM outbox_event
                             WHERE published_at IS NULL AND publish_attempts < :threshold
                             ORDER BY created_at
                             LIMIT :limit
                               FOR UPDATE SKIP LOCKED
                            """)
                    .param("threshold", poisonThreshold)
                    .param("limit", limit)
                    .query(JdbcOutboxRelayStore::event)
                    .list();
            if (claimed.isEmpty()) {
                return BatchResult.EMPTY;
            }
            Map<UUID, PublishOutcome> outcomes = work.apply(claimed);
            Instant now = clock.instant();
            int published = 0, deferred = 0, failed = 0, rejected = 0, poisoned = 0;
            for (OutboxEvent event : claimed) {
                PublishOutcome outcome = outcomes.getOrDefault(event.id(),
                        new PublishOutcome.Failed("NO_OUTCOME", false));
                switch (outcome) {
                    case PublishOutcome.Published p -> {
                        jdbc.sql("UPDATE outbox_event SET published_at = :at, last_error = NULL WHERE id = :id")
                                .param("at", now.atOffset(ZoneOffset.UTC)).param("id", event.id()).update();
                        published++;
                    }
                    case PublishOutcome.Failed f when !f.eventSpecific() -> {
                        // The broker, not the event: record why, count nothing.
                        jdbc.sql("UPDATE outbox_event SET last_error = :e WHERE id = :id")
                                .param("e", bounded(f.code())).param("id", event.id()).update();
                        deferred++;
                    }
                    case PublishOutcome.Failed f -> {
                        int attempts = jdbc.sql("""
                                        UPDATE outbox_event SET publish_attempts = publish_attempts + 1, last_error = :e
                                         WHERE id = :id RETURNING publish_attempts
                                        """)
                                .param("e", bounded(f.code())).param("id", event.id())
                                .query(Integer.class).single();
                        failed++;
                        if (attempts >= poisonThreshold) {
                            poisoned++;
                        }
                    }
                    case PublishOutcome.Rejected r -> {
                        jdbc.sql("""
                                        UPDATE outbox_event SET publish_attempts = GREATEST(publish_attempts, :threshold),
                                               last_error = :e WHERE id = :id
                                        """)
                                .param("threshold", poisonThreshold).param("e", bounded(r.code()))
                                .param("id", event.id()).update();
                        rejected++;
                        poisoned++;
                    }
                }
            }
            return new BatchResult(claimed.size(), published, deferred, failed, rejected, poisoned);
        });
        return result == null ? BatchResult.EMPTY : result;
    }

    @Override
    public int deletePublishedBefore(Instant cutoff, int limit) {
        // The WHERE clause is the retention rule: a publish marker, older than the cutoff. Never an unpublished row.
        return jdbc.sql("""
                        DELETE FROM outbox_event WHERE id IN (
                            SELECT id FROM outbox_event
                             WHERE published_at IS NOT NULL AND published_at < :cutoff
                             ORDER BY published_at
                             LIMIT :limit
                               FOR UPDATE SKIP LOCKED)
                        """)
                .param("cutoff", cutoff.atOffset(ZoneOffset.UTC))
                .param("limit", limit)
                .update();
    }

    @Override
    public List<PoisonedEvent> poisoned(int poisonThreshold, int limit) {
        return jdbc.sql("""
                        SELECT id, tenant_id, topic, event_type, publish_attempts, last_error, created_at
                          FROM outbox_event
                         WHERE published_at IS NULL AND publish_attempts >= :threshold
                         ORDER BY created_at
                         LIMIT :limit
                        """)
                .param("threshold", poisonThreshold)
                .param("limit", limit)
                .query((rs, n) -> new PoisonedEvent(rs.getObject("id", UUID.class), rs.getString("tenant_id"),
                        rs.getString("topic"), rs.getString("event_type"), rs.getInt("publish_attempts"),
                        rs.getString("last_error"), rs.getTimestamp("created_at").toInstant()))
                .list();
    }

    @Override
    public Optional<PoisonedEvent> requeue(UUID eventId, int poisonThreshold) {
        return jdbc.sql("""
                        UPDATE outbox_event o SET publish_attempts = 0
                          FROM (SELECT id, publish_attempts FROM outbox_event WHERE id = :id FOR UPDATE) before
                         WHERE o.id = before.id AND o.published_at IS NULL AND before.publish_attempts >= :threshold
                        RETURNING o.id, o.tenant_id, o.topic, o.event_type, before.publish_attempts, o.last_error,
                                  o.created_at
                        """)
                .param("id", eventId)
                .param("threshold", poisonThreshold)
                .query((rs, n) -> new PoisonedEvent(rs.getObject("id", UUID.class), rs.getString("tenant_id"),
                        rs.getString("topic"), rs.getString("event_type"), rs.getInt("publish_attempts"),
                        rs.getString("last_error"), rs.getTimestamp("created_at").toInstant()))
                .optional();
    }

    @Override
    public Backlog backlog(int poisonThreshold) {
        return jdbc.sql("""
                        SELECT count(*) FILTER (WHERE publish_attempts < :threshold)  AS pending,
                               count(*) FILTER (WHERE publish_attempts >= :threshold) AS poisoned,
                               min(created_at) FILTER (WHERE publish_attempts < :threshold) AS oldest
                          FROM outbox_event WHERE published_at IS NULL
                        """)
                .param("threshold", poisonThreshold)
                .query((rs, n) -> {
                    Timestamp oldest = rs.getTimestamp("oldest");
                    return new Backlog(rs.getLong("pending"), rs.getLong("poisoned"),
                            Optional.ofNullable(oldest).map(Timestamp::toInstant));
                })
                .single();
    }

    private static OutboxEvent event(ResultSet rs, int row) throws SQLException {
        return new OutboxEvent(rs.getObject("id", UUID.class), rs.getString("tenant_id"),
                rs.getString("aggregate_type"), rs.getObject("aggregate_id", UUID.class), rs.getString("topic"),
                rs.getString("event_type"), rs.getInt("schema_version"), rs.getObject("correlation_id", UUID.class),
                JsonColumns.readMap(rs.getString("payload")), rs.getTimestamp("created_at").toInstant());
    }

    private static String bounded(String code) {
        return code.length() <= MAX_ERROR_LENGTH ? code : code.substring(0, MAX_ERROR_LENGTH);
    }
}

// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.aggregator.dlq;

import com.explore.aigateway.aggregator.dlq.DeadLetter.DiscardReason;
import com.explore.aigateway.aggregator.dlq.DeadLetter.Status;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The dead-letter workflow (EVENTS.md section 9, plan 8.5): record entries, and move them only by a two-person
 * decision. One person requests a replay or a discard; a <em>different</em> person approves it, and only the
 * approval acts. Every step is an audit row naming who and when.
 * <p>
 * <b>Why two people.</b> A replay pushes an event a consumer already refused back into that consumer, possibly
 * days later and possibly into a changed schema. A discard is permanent loss of a record of a charged call. Neither
 * should be one person's unreviewed click. The distinction is by token subject, so one person holding both roles
 * still cannot approve their own request, and the table's CHECK constraint refuses it even if this code is wrong.
 * <p>
 * Nothing here is automatic. A record that failed once may fail again, or its data may be stale.
 */
@Service
public class DeadLetterService {

    /** What the consumer hands over when it dead-letters a record. */
    public record Entry(String tenantId, UUID eventId, String sourceTopic, int sourcePartition, long sourceOffset,
                        String dlqTopic, int dlqPartition, long dlqOffset, String reasonCode, int attempts,
                        Instant firstFailureAt) {
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final DeadLetterTransport transport;
    private final Clock clock;

    public DeadLetterService(JdbcClient jdbc, TransactionTemplate tx, DeadLetterTransport transport, Clock clock) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.transport = transport;
        this.clock = clock;
    }

    /**
     * Records an entry. Empty if this source record was already dead-lettered (a crash between the DLQ publish and
     * this insert makes the consumer try again; the first entry stands).
     */
    public Optional<DeadLetter> record(Entry entry) {
        UUID id = UUID.randomUUID();
        Instant now = clock.instant();
        Boolean created = tx.execute(status -> {
            int inserted = jdbc.sql("""
                            INSERT INTO usage_agg.dead_letter (id, tenant_id, event_id, source_topic, source_partition,
                                source_offset, dlq_topic, dlq_partition, dlq_offset, reason_code, attempts,
                                first_failure_at, entered_at, status)
                            VALUES (:id, :tenant, :event, :st, :sp, :so, :dt, :dp, :do, :reason, :attempts, :first,
                                :now, 'PENDING')
                            ON CONFLICT (source_topic, source_partition, source_offset) DO NOTHING
                            """)
                    .param("id", id).param("tenant", entry.tenantId()).param("event", entry.eventId())
                    .param("st", entry.sourceTopic()).param("sp", entry.sourcePartition())
                    .param("so", entry.sourceOffset()).param("dt", entry.dlqTopic())
                    .param("dp", entry.dlqPartition()).param("do", entry.dlqOffset())
                    .param("reason", entry.reasonCode()).param("attempts", entry.attempts())
                    .param("first", entry.firstFailureAt().atOffset(ZoneOffset.UTC))
                    .param("now", now.atOffset(ZoneOffset.UTC))
                    .update();
            if (inserted == 1) {
                audit(id, "system", "ENTERED", Map.of("reason", entry.reasonCode(), "attempts", entry.attempts()), now);
            }
            return inserted == 1;
        });
        return Boolean.TRUE.equals(created) ? find(id) : Optional.empty();
    }

    public List<DeadLetter> list(Optional<Status> status, int limit) {
        String where = status.isPresent() ? "WHERE status = :status" : "";
        JdbcClient.StatementSpec spec = jdbc.sql("SELECT * FROM usage_agg.dead_letter " + where
                + " ORDER BY entered_at LIMIT :limit").param("limit", limit);
        if (status.isPresent()) {
            spec = spec.param("status", status.get().name());
        }
        return spec.query(DeadLetterService::row).list();
    }

    public Optional<DeadLetter> find(UUID id) {
        return jdbc.sql("SELECT * FROM usage_agg.dead_letter WHERE id = :id").param("id", id)
                .query(DeadLetterService::row).optional();
    }

    public DeadLetter requestReplay(UUID id, String actor, String ticket) {
        return request(id, actor, "REPLAY", Status.REPLAY_REQUESTED, null, ticket);
    }

    public DeadLetter requestDiscard(UUID id, String actor, DiscardReason reason, String ticket) {
        return request(id, actor, "DISCARD", Status.DISCARD_REQUESTED, reason, ticket);
    }

    private DeadLetter request(UUID id, String actor, String action, Status to, DiscardReason reason, String ticket) {
        Instant now = clock.instant();
        tx.executeWithoutResult(status -> {
            DeadLetter current = find(id).orElseThrow(DeadLetterException::notFound);
            if (current.status() != Status.PENDING) {
                throw DeadLetterException.wrongState(current.status());
            }
            int updated = jdbc.sql("""
                            UPDATE usage_agg.dead_letter SET status = :to, requested_action = :action,
                                   requested_by = :actor, requested_at = :now, request_reason = :reason, ticket = :ticket
                             WHERE id = :id AND status = 'PENDING'
                            """)
                    .param("to", to.name()).param("action", action).param("actor", actor)
                    .param("now", now.atOffset(ZoneOffset.UTC)).param("reason", reason == null ? null : reason.name())
                    .param("ticket", ticket).param("id", id).update();
            if (updated != 1) {
                throw DeadLetterException.wrongState(find(id).map(DeadLetter::status).orElse(Status.PENDING));
            }
            audit(id, actor, action + "_REQUESTED", details(reason, ticket, null), now);
        });
        return find(id).orElseThrow(DeadLetterException::notFound);
    }

    /** Second person's approval. The only call that replays or discards anything. */
    public DeadLetter approve(UUID id, String approver) {
        DeadLetter entry = find(id).orElseThrow(DeadLetterException::notFound);
        if (entry.status() != Status.REPLAY_REQUESTED && entry.status() != Status.DISCARD_REQUESTED) {
            throw DeadLetterException.wrongState(entry.status());
        }
        if (approver.equals(entry.requestedBy())) {
            throw DeadLetterException.selfApproval();
        }
        return entry.status() == Status.REPLAY_REQUESTED ? replay(entry, approver) : discard(entry, approver);
    }

    /** Sends the entry back to PENDING with no action taken. Either person may withdraw or refuse; both are audited. */
    public DeadLetter reject(UUID id, String actor) {
        Instant now = clock.instant();
        tx.executeWithoutResult(status -> {
            DeadLetter current = find(id).orElseThrow(DeadLetterException::notFound);
            if (current.status() != Status.REPLAY_REQUESTED && current.status() != Status.DISCARD_REQUESTED) {
                throw DeadLetterException.wrongState(current.status());
            }
            jdbc.sql("""
                            UPDATE usage_agg.dead_letter SET status = 'PENDING', requested_action = NULL,
                                   requested_by = NULL, requested_at = NULL, request_reason = NULL, ticket = NULL
                             WHERE id = :id AND status = :was
                            """)
                    .param("id", id).param("was", current.status().name()).update();
            audit(id, actor, "REJECTED", Map.of("was", current.status().name(),
                    "requestedBy", current.requestedBy()), now);
        });
        return find(id).orElseThrow(DeadLetterException::notFound);
    }

    private DeadLetter replay(DeadLetter entry, String approver) {
        DeadLetterTransport.DlqRecord record;
        try {
            record = transport.readDlq(entry.dlqPartition(), entry.dlqOffset()).orElseThrow(() ->
                    new DeadLetterException(HttpStatus.CONFLICT, "DLQ_RECORD_UNAVAILABLE",
                            "The record is no longer on the dead-letter topic (its retention has passed)."));
            transport.republish(record.key(), record.value(), entry.id().toString());
        } catch (DeadLetterTransport.TransportException e) {
            throw new DeadLetterException(HttpStatus.BAD_GATEWAY, "DLQ_REPLAY_FAILED",
                    "The broker could not be reached. Nothing was replayed; the request stays open.");
        }
        // Published, then marked. If this commit fails the entry stays REPLAY_REQUESTED and a retry republishes:
        // a duplicate the consumer's deduplication absorbs. The other order could mark an event replayed that never was.
        Instant now = clock.instant();
        tx.executeWithoutResult(status -> {
            int updated = jdbc.sql("""
                            UPDATE usage_agg.dead_letter SET status = 'REPLAYED', decided_by = :actor, decided_at = :now
                             WHERE id = :id AND status = 'REPLAY_REQUESTED'
                            """)
                    .param("actor", approver).param("now", now.atOffset(ZoneOffset.UTC)).param("id", entry.id())
                    .update();
            if (updated != 1) {
                throw DeadLetterException.wrongState(find(entry.id()).map(DeadLetter::status).orElse(Status.PENDING));
            }
            audit(entry.id(), approver, "REPLAYED", details(null, entry.ticket(), entry.requestedBy()), now);
        });
        return find(entry.id()).orElseThrow(DeadLetterException::notFound);
    }

    private DeadLetter discard(DeadLetter entry, String approver) {
        Instant now = clock.instant();
        tx.executeWithoutResult(status -> {
            int updated = jdbc.sql("""
                            UPDATE usage_agg.dead_letter SET status = 'DISCARDED', decided_by = :actor, decided_at = :now
                             WHERE id = :id AND status = 'DISCARD_REQUESTED'
                            """)
                    .param("actor", approver).param("now", now.atOffset(ZoneOffset.UTC)).param("id", entry.id())
                    .update();
            if (updated != 1) {
                throw DeadLetterException.wrongState(find(entry.id()).map(DeadLetter::status).orElse(Status.PENDING));
            }
            audit(entry.id(), approver, "DISCARDED", details(
                    entry.requestReason() == null ? null : DiscardReason.valueOf(entry.requestReason()),
                    entry.ticket(), entry.requestedBy()), now);
        });
        return find(entry.id()).orElseThrow(DeadLetterException::notFound);
    }

    private static Map<String, Object> details(DiscardReason reason, String ticket, String requestedBy) {
        Map<String, Object> d = new LinkedHashMap<>();
        if (reason != null) {
            d.put("reason", reason.name());
        }
        if (ticket != null) {
            d.put("ticket", ticket);
        }
        if (requestedBy != null) {
            d.put("requestedBy", requestedBy);
        }
        return d;
    }

    private void audit(UUID deadLetterId, String actor, String action, Map<String, Object> details, Instant at) {
        String json;
        try {
            json = JSON.writeValueAsString(details);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
        jdbc.sql("""
                        INSERT INTO usage_agg.dead_letter_audit (id, dead_letter_id, actor, action, details, at)
                        VALUES (:id, :dl, :actor, :action, CAST(:details AS jsonb), :at)
                        """)
                .param("id", UUID.randomUUID()).param("dl", deadLetterId).param("actor", actor)
                .param("action", action).param("details", json).param("at", at.atOffset(ZoneOffset.UTC)).update();
    }

    private static DeadLetter row(ResultSet rs, int n) throws SQLException {
        return new DeadLetter(rs.getObject("id", UUID.class), rs.getString("tenant_id"),
                rs.getObject("event_id", UUID.class), rs.getString("source_topic"), rs.getInt("source_partition"),
                rs.getLong("source_offset"), rs.getString("dlq_topic"), rs.getInt("dlq_partition"),
                rs.getLong("dlq_offset"), rs.getString("reason_code"), rs.getInt("attempts"),
                rs.getTimestamp("first_failure_at").toInstant(), rs.getTimestamp("entered_at").toInstant(),
                Status.valueOf(rs.getString("status")), rs.getString("requested_action"),
                rs.getString("requested_by"), instant(rs.getTimestamp("requested_at")), rs.getString("request_reason"),
                rs.getString("ticket"), rs.getString("decided_by"), instant(rs.getTimestamp("decided_at")));
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}

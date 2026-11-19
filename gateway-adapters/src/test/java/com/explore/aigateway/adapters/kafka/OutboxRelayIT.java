// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.kafka;

import com.explore.aigateway.adapters.persistence.outbox.JdbcOutboxRelayStore;
import com.explore.aigateway.adapters.persistence.outbox.JdbcOutboxStore;
import com.explore.aigateway.adapters.support.AbstractIT;
import com.explore.aigateway.adapters.support.SharedKafka;
import com.explore.aigateway.core.outbox.OutboxEvent;
import com.explore.aigateway.core.outbox.OutboxEvents;
import com.explore.aigateway.core.outbox.OutboxRelay;
import com.explore.aigateway.core.outbox.OutboxRelayStore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 8.1 against real Postgres and a real broker: the relay claims with {@code SKIP LOCKED}, sets the durable
 * publish marker only after an acknowledgement, never poisons on a broker outage, never publishes a payload that
 * fails the privacy policy, and retention deletes only published rows past the replay window.
 * Own schema, so it never collides with the other ITs on the shared Postgres.
 */
@DisplayName("Outbox relay against Postgres and Kafka (plan 8.1)")
class OutboxRelayIT extends AbstractIT {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int THRESHOLD = 3;

    private static JdbcTemplate jdbc;
    private static JdbcOutboxStore outbox;
    private static JdbcOutboxRelayStore relayStore;
    private static KafkaEventPublisher publisher;

    @BeforeAll
    static void setUp() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl(postgresJdbcUrl() + "&currentSchema=relay_it");
        ds.setUser(postgresUsername());
        ds.setPassword(postgresPassword());
        Flyway.configure().dataSource(ds).schemas("relay_it").load().migrate();
        jdbc = new JdbcTemplate(ds);
        outbox = new JdbcOutboxStore(ds);
        relayStore = new JdbcOutboxRelayStore(ds, new DataSourceTransactionManager(ds), Clock.systemUTC());
        publisher = new KafkaEventPublisher(SharedKafka.bootstrapServers(), Duration.ofSeconds(10));
    }

    @AfterAll
    static void tearDown() {
        publisher.close();
    }

    @BeforeEach
    void empty() {
        jdbc.update("DELETE FROM outbox_event");
    }

    private static OutboxEvent event(String tenant, String modelKey) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ledgerId", UUID.randomUUID().toString());
        payload.put("status", "OK");
        payload.put("modelKey", modelKey);
        payload.put("inputTokens", 12);
        payload.put("actualCostUsd", "0.00001200");
        return new OutboxEvent(UUID.randomUUID(), tenant, "invocation", UUID.randomUUID(), OutboxEvents.CALLS_TOPIC,
                OutboxEvents.CALL_RECORDED, 1, UUID.randomUUID(), payload,
                Instant.now().truncatedTo(ChronoUnit.MILLIS));
    }

    private static Set<String> ids(List<OutboxEvent> events) {
        Set<String> ids = new HashSet<>();
        events.forEach(e -> ids.add(e.id().toString()));
        return ids;
    }

    @Test
    @DisplayName("published rows get the marker; records are keyed by tenant and carry the envelope")
    void publishesWithMarkerAndEnvelope() throws Exception {
        String tenant = "relay-" + UUID.randomUUID();
        List<OutboxEvent> events = List.of(event(tenant, "stub-echo"), event(tenant, "stub-echo"),
                event(tenant, "stub-echo"));
        events.forEach(outbox::append);

        OutboxRelayStore.BatchResult pass = new OutboxRelay(relayStore, publisher, Clock.systemUTC(), 10, THRESHOLD)
                .runOnce();
        assertEquals(3, pass.published());
        assertEquals(0, jdbc.queryForObject(
                "SELECT count(*) FROM outbox_event WHERE published_at IS NULL", Integer.class));

        Set<String> expected = ids(events);
        List<ConsumerRecord<String, byte[]>> found = SharedKafka.withIds(
                SharedKafka.readAll(OutboxEvents.CALLS_TOPIC, Duration.ofSeconds(20),
                        all -> SharedKafka.withIds(all, expected).size() >= 3), expected);
        assertEquals(3, found.size());
        for (ConsumerRecord<String, byte[]> record : found) {
            assertEquals(tenant, record.key(), "keyed by tenant: per-tenant ordering");
            JsonNode envelope = JSON.readTree(record.value());
            assertEquals(SharedKafka.eventId(record), envelope.get("eventId").asText());
            assertEquals("gateway.call.recorded", envelope.get("eventType").asText());
            assertEquals(1, envelope.get("schemaVersion").asInt());
            assertEquals(tenant, envelope.get("tenantId").asText());
            assertNotNull(envelope.get("occurredAt"));
            assertNotNull(envelope.get("producedAt"));
            assertEquals("0.00001200", envelope.at("/payload/actualCostUsd").asText(), "money stays a string");
            assertTrue(envelope.at("/payload/actualCostUsd").isTextual());
        }
    }

    @Test
    @DisplayName("four relays at once never publish the same row twice: SKIP LOCKED gives each its own rows")
    void concurrentRelaysShareWithoutDuplicates() throws Exception {
        String tenant = "relay-conc-" + UUID.randomUUID();
        List<OutboxEvent> events = new ArrayList<>();
        for (int i = 0; i < 120; i++) {
            OutboxEvent e = event(tenant, "stub-echo");
            events.add(e);
            outbox.append(e);
        }
        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger published = new AtomicInteger();
        List<Future<?>> relays = new ArrayList<>();
        for (int r = 0; r < 4; r++) {
            OutboxRelay relay = new OutboxRelay(relayStore, publisher, Clock.systemUTC(), 10, THRESHOLD);
            relays.add(pool.submit(() -> {
                start.await();
                OutboxRelayStore.BatchResult pass;
                do {
                    pass = relay.runOnce();
                    published.addAndGet(pass.published());
                } while (pass.claimed() > 0);
                return null;
            }));
        }
        start.countDown();
        for (Future<?> f : relays) {
            f.get();
        }
        pool.shutdown();

        assertEquals(120, published.get(), "every row published once by some relay, none twice, across the four relays");
        Set<String> expected = ids(events);
        List<ConsumerRecord<String, byte[]>> found = SharedKafka.withIds(
                SharedKafka.readAll(OutboxEvents.CALLS_TOPIC, Duration.ofSeconds(30),
                        all -> SharedKafka.withIds(all, expected).size() >= 120), expected);
        assertEquals(120, found.size());
        assertEquals(120, new HashSet<>(found.stream().map(SharedKafka::eventId).toList()).size(),
                "no duplicate records: in a normal run nothing is published twice");
    }

    @Test
    @DisplayName("an unreachable broker defers rows without counting attempts: an outage never poisons the backlog")
    void brokerOutageDefersWithoutPoisoning() {
        String tenant = "relay-down-" + UUID.randomUUID();
        OutboxEvent e = event(tenant, "stub-echo");
        outbox.append(e);
        try (KafkaEventPublisher down = new KafkaEventPublisher("127.0.0.1:1", Duration.ofSeconds(1))) {
            OutboxRelay relay = new OutboxRelay(relayStore, down, Clock.systemUTC(), 10, THRESHOLD);
            for (int i = 0; i < THRESHOLD + 2; i++) {
                assertEquals(1, relay.runOnce().deferred());
            }
        }
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT publish_attempts, last_error, published_at FROM outbox_event WHERE id = ?", e.id());
        assertEquals(0, row.get("publish_attempts"));
        assertNull(row.get("published_at"));
        assertTrue(String.valueOf(row.get("last_error")).matches("[A-Za-z_]+"),
                "only an error class name is stored: " + row.get("last_error"));
        assertEquals(0, relayStore.backlog(THRESHOLD).poisoned());

        assertEquals(1, new OutboxRelay(relayStore, publisher, Clock.systemUTC(), 10, THRESHOLD).runOnce().published(),
                "the broker is back: the deferred row goes out");
    }

    @Test
    @DisplayName("a payload failing the privacy policy is poisoned at once and never reaches the broker")
    void policyViolationNeverPublished() {
        String tenant = "relay-leak-" + UUID.randomUUID();
        OutboxEvent leaky = event(tenant, "a sentence where a model key belongs");
        outbox.append(leaky);

        OutboxRelayStore.BatchResult pass = new OutboxRelay(relayStore, publisher, Clock.systemUTC(), 10, THRESHOLD)
                .runOnce();
        assertEquals(1, pass.rejected());
        List<OutboxRelayStore.PoisonedEvent> poisoned = relayStore.poisoned(THRESHOLD, 10);
        assertEquals(1, poisoned.size());
        assertEquals("PAYLOAD_POLICY: modelKey: not a valid IDENTIFIER", poisoned.get(0).lastError());

        List<ConsumerRecord<String, byte[]>> found = SharedKafka.withIds(
                SharedKafka.readAll(OutboxEvents.CALLS_TOPIC, Duration.ofSeconds(3), all -> false),
                Set.of(leaky.id().toString()));
        assertTrue(found.isEmpty(), "nothing with that event id is on the topic");

        assertEquals(tenant, relayStore.requeue(leaky.id(), THRESHOLD).orElseThrow().tenantId(),
                "an operator can put it back in line");
        assertEquals(1, new OutboxRelay(relayStore, publisher, Clock.systemUTC(), 10, THRESHOLD).runOnce().rejected(),
                "and it is refused again: the policy is not something a requeue gets round");
    }

    @Test
    @DisplayName("retention deletes only published rows past the replay window; an old unpublished row stays")
    void retentionNeedsTheMarkerAndTheWindow() {
        Instant now = Instant.now();
        UUID oldUnpublished = insertRaw(now.minus(Duration.ofDays(60)), null);
        UUID publishedLongAgo = insertRaw(now.minus(Duration.ofDays(20)), now.minus(Duration.ofDays(10)));
        UUID publishedRecently = insertRaw(now.minus(Duration.ofDays(2)), now.minus(Duration.ofDays(1)));

        int deleted = relayStore.deletePublishedBefore(now.minus(Duration.ofDays(7)), 100);

        assertEquals(1, deleted);
        assertFalse(exists(publishedLongAgo));
        assertTrue(exists(oldUnpublished), "never published: never deleted, however old");
        assertTrue(exists(publishedRecently), "inside the replay window: kept");
    }

    @Test
    @DisplayName("the backlog reports pending, poisoned and the oldest pending row")
    void backlog() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        insertRaw(now.minus(Duration.ofMinutes(5)), null);
        insertRaw(now.minus(Duration.ofMinutes(1)), null);
        UUID poisoned = insertRaw(now.minus(Duration.ofMinutes(9)), null);
        jdbc.update("UPDATE outbox_event SET publish_attempts = ? WHERE id = ?", THRESHOLD, poisoned);

        OutboxRelayStore.Backlog backlog = relayStore.backlog(THRESHOLD);
        assertEquals(2, backlog.pending());
        assertEquals(1, backlog.poisoned());
        assertEquals(now.minus(Duration.ofMinutes(5)), backlog.oldestPending().orElseThrow());
    }

    private static UUID insertRaw(Instant createdAt, Instant publishedAt) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                        INSERT INTO outbox_event (id, tenant_id, aggregate_type, aggregate_id, topic, event_type,
                            schema_version, payload, created_at, published_at)
                        VALUES (?, 'tenant-r', 'invocation', ?, 'gateway.calls.v1', 'gateway.call.recorded', 1,
                            '{}'::jsonb, ?, ?)
                        """, id, UUID.randomUUID(), java.sql.Timestamp.from(createdAt),
                publishedAt == null ? null : java.sql.Timestamp.from(publishedAt));
        return id;
    }

    private static boolean exists(UUID id) {
        return jdbc.queryForObject("SELECT count(*) FROM outbox_event WHERE id = ?", Integer.class, id) == 1;
    }
}

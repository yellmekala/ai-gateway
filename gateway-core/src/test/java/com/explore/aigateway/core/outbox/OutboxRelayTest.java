// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.outbox;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The relay's decisions (plan 8.1), against an in-memory store that records outcomes the way the JDBC store
 * does. {@code OutboxRelayIT} runs the same rules against Postgres and a real broker.
 */
@DisplayName("Outbox relay decisions")
class OutboxRelayTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-10T09:00:00Z"), ZoneOffset.UTC);
    private static final int THRESHOLD = 3;

    /** Records outcomes with the semantics documented on {@link OutboxRelayStore#relayBatch}. */
    static final class MemoryStore implements OutboxRelayStore {
        final Map<UUID, Row> rows = new LinkedHashMap<>();

        static final class Row {
            final OutboxEvent event;
            Instant publishedAt;
            int attempts;
            String lastError;

            Row(OutboxEvent event) {
                this.event = event;
            }
        }

        void add(OutboxEvent event) {
            rows.put(event.id(), new Row(event));
        }

        @Override
        public BatchResult relayBatch(int limit, int poisonThreshold,
                                      Function<List<OutboxEvent>, Map<UUID, PublishOutcome>> work) {
            List<OutboxEvent> claimed = rows.values().stream()
                    .filter(r -> r.publishedAt == null && r.attempts < poisonThreshold)
                    .sorted(Comparator.comparing(r -> r.event.createdAt()))
                    .limit(limit).map(r -> r.event).toList();
            if (claimed.isEmpty()) {
                return BatchResult.EMPTY;
            }
            Map<UUID, PublishOutcome> outcomes = work.apply(claimed);
            int published = 0, deferred = 0, failed = 0, rejected = 0, poisoned = 0;
            for (OutboxEvent event : claimed) {
                Row row = rows.get(event.id());
                switch (outcomes.get(event.id())) {
                    case PublishOutcome.Published p -> {
                        row.publishedAt = CLOCK.instant();
                        published++;
                    }
                    case PublishOutcome.Failed f when !f.eventSpecific() -> {
                        row.lastError = f.code();
                        deferred++;
                    }
                    case PublishOutcome.Failed f -> {
                        row.attempts++;
                        row.lastError = f.code();
                        failed++;
                        if (row.attempts >= poisonThreshold) {
                            poisoned++;
                        }
                    }
                    case PublishOutcome.Rejected r -> {
                        row.attempts = Math.max(row.attempts, poisonThreshold);
                        row.lastError = r.code();
                        rejected++;
                        poisoned++;
                    }
                }
            }
            return new BatchResult(claimed.size(), published, deferred, failed, rejected, poisoned);
        }

        @Override
        public int deletePublishedBefore(Instant cutoff, int limit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<PoisonedEvent> poisoned(int poisonThreshold, int limit) {
            return rows.values().stream().filter(r -> r.publishedAt == null && r.attempts >= poisonThreshold)
                    .map(r -> new PoisonedEvent(r.event.id(), r.event.tenantId(), r.event.topic(),
                            r.event.eventType(), r.attempts, r.lastError, r.event.createdAt()))
                    .toList();
        }

        @Override
        public Optional<PoisonedEvent> requeue(UUID eventId, int poisonThreshold) {
            Row row = rows.get(eventId);
            if (row == null || row.publishedAt != null || row.attempts < poisonThreshold) {
                return Optional.empty();
            }
            PoisonedEvent before = new PoisonedEvent(eventId, row.event.tenantId(), row.event.topic(),
                    row.event.eventType(), row.attempts, row.lastError, row.event.createdAt());
            row.attempts = 0;
            return Optional.of(before);
        }

        @Override
        public Backlog backlog(int poisonThreshold) {
            return new Backlog(rows.values().stream().filter(r -> r.publishedAt == null).count(),
                    poisoned(poisonThreshold, Integer.MAX_VALUE).size(), Optional.empty());
        }
    }

    /** A broker double: decides each event's outcome by a rule, and records what it was given. */
    static final class ScriptedPublisher implements EventPublisher {
        final List<UUID> sent = new ArrayList<>();
        Function<OutboxEvent, PublishOutcome> rule = e -> PublishOutcome.PUBLISHED;

        @Override
        public Map<UUID, PublishOutcome> publish(List<OutboxEvent> events, Instant producedAt) {
            Map<UUID, PublishOutcome> out = new HashMap<>();
            for (OutboxEvent e : events) {
                sent.add(e.id());
                out.put(e.id(), rule.apply(e));
            }
            return out;
        }
    }

    private static OutboxEvent event(int minute, String modelKey) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ledgerId", UUID.randomUUID().toString());
        payload.put("status", "OK");
        payload.put("modelKey", modelKey);
        return new OutboxEvent(UUID.randomUUID(), "tenant-a", "invocation", UUID.randomUUID(),
                OutboxEvents.CALLS_TOPIC, OutboxEvents.CALL_RECORDED, 1, UUID.randomUUID(), payload,
                Instant.parse("2026-11-10T08:00:00Z").plusSeconds(60L * minute));
    }

    private final MemoryStore store = new MemoryStore();
    private final ScriptedPublisher publisher = new ScriptedPublisher();
    private final OutboxRelay relay = new OutboxRelay(store, publisher, CLOCK, 2, THRESHOLD);

    @Test
    @DisplayName("publishes oldest first in batches and sets the durable publish marker")
    void publishesAndMarks() {
        OutboxEvent first = event(1, "m");
        OutboxEvent second = event(2, "m");
        OutboxEvent third = event(3, "m");
        store.add(third);
        store.add(first);
        store.add(second);

        OutboxRelayStore.BatchResult pass = relay.runOnce();
        assertEquals(2, pass.published());
        assertEquals(List.of(first.id(), second.id()), publisher.sent);
        assertNotNull(store.rows.get(first.id()).publishedAt);
        assertNull(store.rows.get(third.id()).publishedAt, "batch size 2: the third waits for the next pass");

        relay.runOnce();
        assertEquals(1, publisher.sent.stream().filter(third.id()::equals).count());
        assertEquals(OutboxRelayStore.BatchResult.EMPTY, relay.runOnce(), "nothing left: nothing sent again");
    }

    @Test
    @DisplayName("a broker outage defers events without counting attempts, so an outage never poisons a backlog")
    void brokerOutageDoesNotPoison() {
        OutboxEvent e = event(1, "m");
        store.add(e);
        publisher.rule = x -> new PublishOutcome.Failed("TimeoutException", false);

        for (int i = 0; i < 10; i++) {
            assertEquals(1, relay.runOnce().deferred());
        }
        assertEquals(0, store.rows.get(e.id()).attempts);
        assertEquals("TimeoutException", store.rows.get(e.id()).lastError);
        assertTrue(store.poisoned(THRESHOLD, 10).isEmpty());

        publisher.rule = x -> PublishOutcome.PUBLISHED;
        assertEquals(1, relay.runOnce().published(), "the broker came back: the event goes out");
    }

    @Test
    @DisplayName("an event-specific failure counts, and at the threshold the row stops being retried")
    void eventSpecificFailurePoisons() {
        OutboxEvent bad = event(1, "m");
        OutboxEvent good = event(2, "m");
        store.add(bad);
        store.add(good);
        publisher.rule = x -> x.id().equals(bad.id())
                ? new PublishOutcome.Failed("RecordTooLargeException", true) : PublishOutcome.PUBLISHED;

        relay.runOnce();
        relay.runOnce();
        OutboxRelayStore.BatchResult third = relay.runOnce();
        assertEquals(1, third.newlyPoisoned());
        assertNotNull(store.rows.get(good.id()).publishedAt, "one bad event does not hold up the others");

        int sentBefore = publisher.sent.size();
        relay.runOnce();
        assertEquals(sentBefore, publisher.sent.size(), "a poisoned row is not tried again");
        assertEquals(1, store.poisoned(THRESHOLD, 10).size());
    }

    @Test
    @DisplayName("a payload that fails the privacy policy is never handed to the broker and is poisoned at once")
    void policyViolationNeverPublished() {
        OutboxEvent leaky = event(1, "this is a sentence, not a model key");
        store.add(leaky);

        OutboxRelayStore.BatchResult pass = relay.runOnce();
        assertEquals(1, pass.rejected());
        assertEquals(1, pass.newlyPoisoned());
        assertFalse(publisher.sent.contains(leaky.id()));
        String error = store.rows.get(leaky.id()).lastError;
        assertTrue(error.startsWith("PAYLOAD_POLICY: modelKey"), error);
        assertFalse(error.contains("sentence"), "the recorded error never quotes the value");
    }

    @Test
    @DisplayName("an operator requeue puts a poisoned row back in line; nothing is ever dropped")
    void requeue() {
        OutboxEvent bad = event(1, "m");
        store.add(bad);
        publisher.rule = x -> new PublishOutcome.Failed("SerializationException", true);
        for (int i = 0; i < THRESHOLD; i++) {
            relay.runOnce();
        }
        assertEquals(1, store.backlog(THRESHOLD).poisoned());

        assertTrue(store.requeue(bad.id(), THRESHOLD).isPresent());
        publisher.rule = x -> PublishOutcome.PUBLISHED;
        assertEquals(1, relay.runOnce().published());
        assertTrue(store.requeue(bad.id(), THRESHOLD).isEmpty(), "a published row cannot be requeued");
    }

    @Test
    @DisplayName("an event the publisher said nothing about is treated as unacknowledged, not as published")
    void missingOutcomeIsNotPublished() {
        OutboxEvent e = event(1, "m");
        store.add(e);
        EventPublisher silent = (events, at) -> Map.of();
        OutboxRelayStore.BatchResult pass = new OutboxRelay(store, silent, CLOCK, 10, THRESHOLD).runOnce();
        assertEquals(1, pass.deferred());
        assertNull(store.rows.get(e.id()).publishedAt);
    }
}

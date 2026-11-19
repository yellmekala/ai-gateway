// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.kafka;

import com.explore.aigateway.core.outbox.EventPublisher;
import com.explore.aigateway.core.outbox.OutboxEvent;
import com.explore.aigateway.core.outbox.PublishOutcome;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.errors.InvalidTopicException;
import org.apache.kafka.common.errors.RecordBatchTooLargeException;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.apache.kafka.common.errors.SerializationException;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Publishes outbox events to Kafka, keyed by tenant (EVENTS.md section 2: per-tenant ordering, nothing across).
 * <p>
 * <b>Settings that matter.</b> {@code acks=all} and the idempotent producer, so a retry inside the client cannot
 * write a record twice. That is producer-side deduplication within one session only; delivery stays
 * at-least-once end to end. A relay that crashes after the acknowledgement and
 * before its commit publishes the row again, and consumers deduplicate by event id.
 * <p>
 * <b>Bounded.</b> {@code max.block.ms} caps the wait for metadata when the broker is down, and
 * {@code delivery.timeout.ms} caps the wait for an acknowledgement, so one pass of the relay cannot hang on an
 * outage. Whatever is unacknowledged at the deadline is a broker failure, not the event's fault.
 */
public final class KafkaEventPublisher implements EventPublisher, AutoCloseable {

    private final Producer<String, byte[]> producer;
    private final Duration sendTimeout;

    public KafkaEventPublisher(String bootstrapServers, Duration sendTimeout) {
        this(new KafkaProducer<>(properties(bootstrapServers, sendTimeout)), sendTimeout);
    }

    KafkaEventPublisher(Producer<String, byte[]> producer, Duration sendTimeout) {
        this.producer = producer;
        this.sendTimeout = sendTimeout;
    }

    static Properties properties(String bootstrapServers, Duration sendTimeout) {
        int timeout = (int) sendTimeout.toMillis();
        int linger = 5;
        int request = Math.max(500, timeout / 2);
        Properties p = new Properties();
        p.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        p.put(ProducerConfig.CLIENT_ID_CONFIG, "gateway-outbox-relay");
        p.put(ProducerConfig.ACKS_CONFIG, "all");
        p.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);
        p.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, timeout);
        p.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, request);
        // Kafka requires delivery >= linger + request; the relay's own deadline still bounds the wait.
        p.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, Math.max(timeout, linger + request));
        p.put(ProducerConfig.LINGER_MS_CONFIG, linger);
        p.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        p.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName());
        return p;
    }

    @Override
    public Map<UUID, PublishOutcome> publish(List<OutboxEvent> events, Instant producedAt) {
        Map<UUID, Future<RecordMetadata>> pending = new LinkedHashMap<>();
        Map<UUID, PublishOutcome> outcomes = new HashMap<>();
        for (OutboxEvent event : events) {
            try {
                ProducerRecord<String, byte[]> record = new ProducerRecord<>(event.topic(), null, event.tenantId(),
                        EventEnvelopes.bytes(event, producedAt), List.of(
                        header("eventId", event.id().toString()),
                        header("eventType", event.eventType()),
                        header("schemaVersion", Integer.toString(event.schemaVersion()))));
                pending.put(event.id(), producer.send(record));
            } catch (RuntimeException e) {
                // send() throws synchronously when metadata cannot be fetched in max.block.ms (broker down) or
                // the record is refused before it is queued.
                outcomes.put(event.id(), classify(e));
            }
        }
        long deadline = System.nanoTime() + sendTimeout.toNanos();
        for (Map.Entry<UUID, Future<RecordMetadata>> sent : pending.entrySet()) {
            try {
                long remaining = Math.max(0, deadline - System.nanoTime());
                sent.getValue().get(remaining, TimeUnit.NANOSECONDS);
                outcomes.put(sent.getKey(), PublishOutcome.PUBLISHED);
            } catch (ExecutionException e) {
                outcomes.put(sent.getKey(), classify(e.getCause()));
            } catch (TimeoutException e) {
                outcomes.put(sent.getKey(), new PublishOutcome.Failed("SEND_TIMEOUT", false));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                outcomes.put(sent.getKey(), new PublishOutcome.Failed("INTERRUPTED", false));
            }
        }
        return outcomes;
    }

    /**
     * Event-specific: retrying this record cannot succeed. Everything else (timeouts, network, leader changes,
     * an unreachable broker) is the broker's problem and costs the row no attempt.
     */
    static PublishOutcome.Failed classify(Throwable failure) {
        boolean eventSpecific = failure instanceof RecordTooLargeException
                || failure instanceof RecordBatchTooLargeException
                || failure instanceof SerializationException
                || failure instanceof InvalidTopicException;
        return new PublishOutcome.Failed(failure == null ? "UNKNOWN" : failure.getClass().getSimpleName(),
                eventSpecific);
    }

    private static RecordHeader header(String name, String value) {
        return new RecordHeader(name, value.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public void close() {
        producer.close(Duration.ofSeconds(5));
    }
}

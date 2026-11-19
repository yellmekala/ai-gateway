// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.aggregator.consume;

import com.explore.aigateway.aggregator.config.AggregatorProperties;
import com.explore.aigateway.aggregator.dlq.DeadLetterService;
import com.explore.aigateway.aggregator.dlq.DeadLetterTransport;
import com.explore.aigateway.aggregator.event.EventParser;
import com.explore.aigateway.aggregator.event.ParsedEvent;
import com.explore.aigateway.aggregator.event.PoisonEventException;
import com.explore.aigateway.aggregator.rollup.UsageEventProcessor;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.WakeupException;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;

import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Consumes {@code gateway.calls.v1} and applies each event to the rollups (plan 8.4, 8.5, 8.6).
 * <p>
 * <b>Commit after handling, never before.</b> Offsets are committed only for records that were applied, found to
 * be duplicates, ignored as not-a-call, or safely dead-lettered. A crash between handling and committing replays
 * records, which the processor absorbs by event id.
 * <p>
 * <b>Three kinds of failure, three responses</b> (EVENTS.md section 8):
 * <ul>
 *   <li><em>The record is poison</em> (unparseable, incompatible): dead-letter it at once.</li>
 *   <li><em>The event fails to process</em> (the database refuses its data): retry within a small budget, then
 *       dead-letter it. It is this event's problem.</li>
 *   <li><em>The environment fails</em> (database or broker unavailable): do not commit, rewind to the record,
 *       back off and try again, for as long as it takes. It is not the event's fault, so nothing is dead-lettered
 *       and nothing is lost; rollups catch up when the dependency returns (plan 8.6).</li>
 * </ul>
 * One thread owns the Kafka consumer, which is not thread-safe.
 */
@Component
public class EventConsumer implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(EventConsumer.class);

    private enum Result { HANDLED, ENVIRONMENT_DOWN, STOPPED }

    private final AggregatorProperties properties;
    private final EventParser parser;
    private final UsageEventProcessor processor;
    private final DeadLetterTransport transport;
    private final DeadLetterService deadLetters;
    private final Clock clock;
    private final Counter applied;
    private final Counter duplicate;
    private final Counter ignored;
    private final Counter deadLettered;
    private final Counter environmentRetries;
    private final AtomicLong lag = new AtomicLong();

    private volatile boolean running;
    private volatile KafkaConsumer<String, byte[]> consumer;
    private Thread thread;

    public EventConsumer(AggregatorProperties properties, EventParser parser, UsageEventProcessor processor,
                         DeadLetterTransport transport, DeadLetterService deadLetters, Clock clock,
                         MeterRegistry meters) {
        this.properties = properties;
        this.parser = parser;
        this.processor = processor;
        this.transport = transport;
        this.deadLetters = deadLetters;
        this.clock = clock;
        // Outcome only: no tenant, event id or reason text as a label.
        this.applied = meters.counter("aggregator.events", "outcome", "applied");
        this.duplicate = meters.counter("aggregator.events", "outcome", "duplicate");
        this.ignored = meters.counter("aggregator.events", "outcome", "ignored");
        this.deadLettered = meters.counter("aggregator.events", "outcome", "dead_lettered");
        this.environmentRetries = meters.counter("aggregator.environment.retries");
        Gauge.builder("aggregator.consumer.lag", lag, AtomicLong::get).register(meters);
    }

    @EventListener(ApplicationReadyEvent.class)
    void startWhenReady() {
        if (properties.consumer().enabled()) {
            start();
        }
    }

    public synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        thread = new Thread(this::loop, "usage-aggregator-consumer");
        thread.setDaemon(true);
        thread.start();
    }

    /** Stops the loop and waits for it. Uncommitted work is redelivered on the next start; nothing is lost. */
    public synchronized void stop() {
        running = false;
        KafkaConsumer<String, byte[]> c = consumer;
        if (c != null) {
            c.wakeup();
        }
        if (thread != null) {
            thread.interrupt();
            try {
                thread.join(15_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            thread = null;
        }
    }

    public boolean isRunning() {
        return running && thread != null && thread.isAlive();
    }

    public long lag() {
        return lag.get();
    }

    @Override
    public void close() {
        stop();
    }

    private Properties consumerProperties() {
        Properties p = new Properties();
        p.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, properties.kafka().bootstrapServers());
        p.put(ConsumerConfig.GROUP_ID_CONFIG, properties.kafka().groupId());
        p.put(ConsumerConfig.CLIENT_ID_CONFIG, "usage-aggregator");
        p.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        p.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        p.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, 100);
        p.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        p.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        return p;
    }

    private void loop() {
        long backoffMillis = properties.consumer().eventBackoff().toMillis();
        long backoffMax = properties.consumer().outageBackoffMax().toMillis();
        while (running) {
            try (KafkaConsumer<String, byte[]> kafka = new KafkaConsumer<>(consumerProperties())) {
                consumer = kafka;
                kafka.subscribe(List.of(properties.kafka().callsTopic()));
                while (running) {
                    ConsumerRecords<String, byte[]> records = kafka.poll(properties.consumer().pollTimeout());
                    Map<TopicPartition, OffsetAndMetadata> done = new HashMap<>();
                    Result stopped = null;
                    TopicPartition failedPartition = null;
                    long failedOffset = -1;
                    partitions:
                    for (TopicPartition tp : records.partitions()) {
                        for (ConsumerRecord<String, byte[]> record : records.records(tp)) {
                            Result result = handle(record);
                            if (result != Result.HANDLED) {
                                stopped = result;
                                failedPartition = tp;
                                failedOffset = record.offset();
                                break partitions;
                            }
                            done.put(tp, new OffsetAndMetadata(record.offset() + 1));
                        }
                    }
                    if (!done.isEmpty()) {
                        kafka.commitSync(done);
                        backoffMillis = properties.consumer().eventBackoff().toMillis();
                    }
                    if (stopped == Result.STOPPED) {
                        return;
                    }
                    if (stopped == Result.ENVIRONMENT_DOWN) {
                        // Rewind to the first record not handled, in every partition of this batch, so the next
                        // poll returns it again. Nothing past it was committed.
                        for (TopicPartition tp : records.partitions()) {
                            if (tp.equals(failedPartition)) {
                                kafka.seek(tp, failedOffset);
                            } else if (!done.containsKey(tp)) {
                                kafka.seek(tp, records.records(tp).get(0).offset());
                            }
                        }
                        environmentRetries.increment();
                        sleep(backoffMillis);
                        backoffMillis = Math.min(backoffMax, backoffMillis * 2);
                    }
                    long total = 0;
                    for (TopicPartition tp : kafka.assignment()) {
                        total += kafka.currentLag(tp).orElse(0);
                    }
                    lag.set(total);
                }
            } catch (WakeupException e) {
                // stop() asked for it
                return;
            } catch (RuntimeException e) {
                // The broker is unreachable or the group was disturbed: start a fresh consumer after a pause.
                // Whatever was uncommitted is read again.
                if (running) {
                    log.warn("Consumer loop restarting after {}; broker unavailable?", e.getClass().getSimpleName());
                    environmentRetries.increment();
                    sleep(backoffMax);
                }
            } finally {
                consumer = null;
            }
        }
    }

    private Result handle(ConsumerRecord<String, byte[]> record) {
        int attempts = 0;
        Instant firstFailure = null;
        while (running) {
            attempts++;
            try {
                Optional<ParsedEvent> event = parser.parse(record.key(), record.value());
                if (event.isEmpty()) {
                    ignored.increment();
                } else if (processor.apply(event.get()) == UsageEventProcessor.Outcome.APPLIED) {
                    applied.increment();
                } else {
                    duplicate.increment();
                }
                return Result.HANDLED;
            } catch (PoisonEventException poison) {
                return deadLetter(record, poison.code(), attempts, clock.instant());
            } catch (RuntimeException failure) {
                if (isEnvironment(failure)) {
                    return Result.ENVIRONMENT_DOWN;
                }
                if (firstFailure == null) {
                    firstFailure = clock.instant();
                }
                if (attempts >= properties.consumer().retryBudget()) {
                    return deadLetter(record, "PROCESSING_FAILED:" + failure.getClass().getSimpleName(), attempts,
                            firstFailure);
                }
                sleep(properties.consumer().eventBackoff().toMillis());
            }
        }
        return Result.STOPPED;
    }

    /**
     * A database that cannot be reached, a transaction that cannot start, a timeout: not this event's fault. A
     * constraint or numeric-range refusal ({@link DataIntegrityViolationException}) and anything unexpected is.
     */
    static boolean isEnvironment(RuntimeException failure) {
        if (failure instanceof DataIntegrityViolationException) {
            return false;
        }
        return failure instanceof DataAccessException || failure instanceof TransactionException;
    }

    private Result deadLetter(ConsumerRecord<String, byte[]> record, String reason, int attempts, Instant firstFailure) {
        try {
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("dlq.reason", reason);
            headers.put("dlq.attempts", Integer.toString(attempts));
            headers.put("dlq.firstFailureAt", firstFailure.toString());
            headers.put("dlq.sourceTopic", record.topic());
            headers.put("dlq.sourcePartition", Integer.toString(record.partition()));
            headers.put("dlq.sourceOffset", Long.toString(record.offset()));
            DeadLetterTransport.Published at = transport.sendToDlq(record.key(), record.value(), headers);
            deadLetters.record(new DeadLetterService.Entry(record.key(), null, record.topic(), record.partition(),
                    record.offset(), properties.kafka().dlqTopic(), at.partition(), at.offset(), reason, attempts,
                    firstFailure));
            deadLettered.increment();
            // One dead letter means something is wrong: alert on the first, with a named owner (EVENTS.md section 9).
            // The reason is a code; the record's contents are never logged.
            log.error("Dead-lettered {}[{}]@{} reason={} attempts={} owner={}", record.topic(), record.partition(),
                    record.offset(), reason, attempts, properties.alertOwner());
            return Result.HANDLED;
        } catch (DeadLetterTransport.TransportException | DataAccessException | TransactionException e) {
            // Could not park it safely, so do not commit past it: try the whole record again after a pause.
            log.warn("Could not dead-letter {}[{}]@{}: {}", record.topic(), record.partition(), record.offset(),
                    e.getClass().getSimpleName());
            return Result.ENVIRONMENT_DOWN;
        }
    }

    private void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            // stop() interrupts to cut a backoff short; the loop condition ends the run.
            Thread.currentThread().interrupt();
        }
    }
}

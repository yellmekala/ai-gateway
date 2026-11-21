// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.aggregator.dlq;

import com.explore.aigateway.aggregator.config.AggregatorProperties;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Dead-letter and replay over Kafka. The producer is created lazily, so the application starts (and serves its
 * rollup API) with the broker down.
 */
@Component
public class KafkaDeadLetterTransport implements DeadLetterTransport, AutoCloseable {

    private final AggregatorProperties.Kafka config;
    private volatile KafkaProducer<String, byte[]> producer;

    public KafkaDeadLetterTransport(AggregatorProperties properties) {
        this.config = properties.kafka();
    }

    private KafkaProducer<String, byte[]> producer() {
        KafkaProducer<String, byte[]> p = producer;
        if (p == null) {
            synchronized (this) {
                if (producer == null) {
                    int timeout = (int) config.sendTimeout().toMillis();
                    int request = Math.max(500, timeout / 2);
                    Properties props = new Properties();
                    props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, config.bootstrapServers());
                    props.put(ProducerConfig.CLIENT_ID_CONFIG, "usage-aggregator-dlq");
                    props.put(ProducerConfig.ACKS_CONFIG, "all");
                    props.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);
                    props.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, timeout);
                    props.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, request);
                    props.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, Math.max(timeout, request + 5));
                    props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
                    props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName());
                    producer = new KafkaProducer<>(props);
                }
                p = producer;
            }
        }
        return p;
    }

    @Override
    public Published sendToDlq(String key, byte[] value, Map<String, String> headers) {
        List<org.apache.kafka.common.header.Header> kafkaHeaders = new ArrayList<>();
        headers.forEach((k, v) -> kafkaHeaders.add(new RecordHeader(k, v.getBytes(StandardCharsets.UTF_8))));
        RecordMetadata meta = send(new ProducerRecord<>(config.dlqTopic(), null, key, value, kafkaHeaders));
        return new Published(meta.partition(), meta.offset());
    }

    @Override
    public void republish(String key, byte[] value, String deadLetterId) {
        send(new ProducerRecord<>(config.callsTopic(), null, key, value, List.of(
                new RecordHeader("replayOf", deadLetterId.getBytes(StandardCharsets.UTF_8)))));
    }

    private RecordMetadata send(ProducerRecord<String, byte[]> record) {
        try {
            return producer().send(record).get(config.sendTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (ExecutionException e) {
            throw new TransportException(e.getCause() == null ? "UNKNOWN" : e.getCause().getClass().getSimpleName(), e);
        } catch (TimeoutException e) {
            throw new TransportException("SEND_TIMEOUT", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TransportException("INTERRUPTED", e);
        } catch (RuntimeException e) {
            // send() itself throws when metadata cannot be fetched in max.block.ms: the broker is down.
            throw new TransportException(e.getClass().getSimpleName(), e);
        }
    }

    @Override
    public Optional<DlqRecord> readDlq(int partition, long offset) {
        Properties props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, config.bootstrapServers());
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        props.put(ConsumerConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, (int) config.sendTimeout().toMillis());
        TopicPartition tp = new TopicPartition(config.dlqTopic(), partition);
        try (KafkaConsumer<String, byte[]> consumer = new KafkaConsumer<>(props)) {
            consumer.assign(List.of(tp));
            long start = consumer.beginningOffsets(List.of(tp)).getOrDefault(tp, 0L);
            if (offset < start) {
                return Optional.empty();
            }
            consumer.seek(tp, offset);
            long deadline = System.nanoTime() + config.sendTimeout().toNanos();
            while (System.nanoTime() < deadline) {
                for (ConsumerRecord<String, byte[]> r : consumer.poll(Duration.ofMillis(250))) {
                    if (r.offset() == offset) {
                        return Optional.of(new DlqRecord(r.key(), r.value()));
                    }
                }
            }
            return Optional.empty();
        } catch (RuntimeException e) {
            throw new TransportException(e.getClass().getSimpleName(), e);
        }
    }

    @Override
    public void close() {
        KafkaProducer<String, byte[]> p = producer;
        if (p != null) {
            p.close(Duration.ofSeconds(5));
        }
    }
}

// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.support;

import com.explore.aigateway.adapters.kafka.KafkaTopics;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * One Kafka broker per JVM, started on first use: only the Phase 8 tests pay for it. Same singleton rule as
 * {@link AbstractIT}: no {@code @Container}, never stopped, reaped by Ryuk.
 * <p>
 * The official {@code apache/kafka} image in KRaft mode, the same image the guide and the demo use.
 */
public final class SharedKafka {

    public static final DockerImageName IMAGE = DockerImageName.parse("apache/kafka:3.9.1");

    private static final class Holder {
        static final KafkaContainer KAFKA = start();

        private static KafkaContainer start() {
            KafkaContainer kafka = new KafkaContainer(IMAGE).withStartupTimeout(Duration.ofMinutes(3));
            kafka.start();
            KafkaTopics.ensure(kafka.getBootstrapServers(), (short) 1, Duration.ofSeconds(30));
            return kafka;
        }
    }

    private SharedKafka() {
    }

    public static String bootstrapServers() {
        return Holder.KAFKA.getBootstrapServers();
    }

    /**
     * Reads {@code topic} from the beginning until {@code stop} holds for the records collected so far, or the
     * timeout passes. Returns every record read, so a test can count duplicates.
     */
    public static List<ConsumerRecord<String, byte[]>> readAll(String topic, Duration timeout,
                                                              Predicate<List<ConsumerRecord<String, byte[]>>> stop) {
        Properties p = new Properties();
        p.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers());
        p.put(ConsumerConfig.GROUP_ID_CONFIG, "test-reader-" + UUID.randomUUID());
        p.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        p.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        p.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        List<ConsumerRecord<String, byte[]>> all = new ArrayList<>();
        try (KafkaConsumer<String, byte[]> consumer = new KafkaConsumer<>(p)) {
            List<TopicPartition> partitions = consumer.partitionsFor(topic).stream()
                    .map(info -> new TopicPartition(topic, info.partition())).toList();
            consumer.assign(partitions);
            consumer.seekToBeginning(partitions);
            long deadline = System.nanoTime() + timeout.toNanos();
            while (System.nanoTime() < deadline && !stop.test(all)) {
                consumer.poll(Duration.ofMillis(250)).forEach(all::add);
            }
        }
        return all;
    }

    /** The {@code eventId} header of a record. */
    public static String eventId(ConsumerRecord<String, byte[]> record) {
        return new String(record.headers().lastHeader("eventId").value(), StandardCharsets.UTF_8);
    }

    /** Records whose eventId header is in {@code ids}. */
    public static List<ConsumerRecord<String, byte[]>> withIds(List<ConsumerRecord<String, byte[]>> records,
                                                              Set<String> ids) {
        return records.stream().filter(r -> r.headers().lastHeader("eventId") != null && ids.contains(eventId(r)))
                .toList();
    }
}

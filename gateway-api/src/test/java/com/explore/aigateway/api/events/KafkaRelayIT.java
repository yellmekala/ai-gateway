// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.events;

import com.explore.aigateway.api.support.AbstractApiIT;
import com.explore.aigateway.api.support.TestTokens;
import com.fasterxml.jackson.databind.JsonNode;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The whole producer path in the running application (plan 8.1, 8.3, and the serving half of 8.6): a governed call
 * commits its ledger row and outbox row, the relay publishes the event, and the record on the topic carries
 * identifiers and numbers but not one word of the prompt.
 * <p>
 * Then the broker is paused, as an outage. Calls keep succeeding at normal speed, because nothing on the request
 * path talks to Kafka; their events wait in Postgres with no attempts counted; when the broker returns they are
 * published. This class runs its own application context (the relay is on here and off everywhere else).
 */
@DisplayName("Outbox relay in the running gateway, and a broker outage (plan 8.1, 8.6)")
class KafkaRelayIT extends AbstractApiIT {

    private static final KafkaContainer KAFKA = new KafkaContainer(DockerImageName.parse("apache/kafka:3.9.1"))
            .withStartupTimeout(Duration.ofMinutes(3));

    static {
        KAFKA.start();
    }

    @DynamicPropertySource
    static void relay(DynamicPropertyRegistry registry) {
        registry.add("gateway.outbox.relay.enabled", () -> "true");
        registry.add("gateway.outbox.relay.bootstrap-servers", KAFKA::getBootstrapServers);
        registry.add("gateway.outbox.relay.interval", () -> "200ms");
        registry.add("gateway.outbox.relay.send-timeout", () -> "2s");
    }

    private static List<ConsumerRecord<String, byte[]>> read(String topic, String tenant, int atLeast, Duration timeout) {
        Properties p = new Properties();
        p.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        p.put(ConsumerConfig.GROUP_ID_CONFIG, "it-" + UUID.randomUUID());
        p.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        p.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        List<ConsumerRecord<String, byte[]>> mine = new ArrayList<>();
        try (KafkaConsumer<String, byte[]> consumer = new KafkaConsumer<>(p)) {
            long deadline = System.nanoTime() + timeout.toNanos();
            List<TopicPartition> partitions = List.of();
            while (partitions.isEmpty() && System.nanoTime() < deadline) {
                partitions = consumer.partitionsFor(topic).stream()
                        .map(i -> new TopicPartition(topic, i.partition())).toList();
            }
            consumer.assign(partitions);
            consumer.seekToBeginning(partitions);
            while (mine.size() < atLeast && System.nanoTime() < deadline) {
                for (ConsumerRecord<String, byte[]> r : consumer.poll(Duration.ofMillis(250))) {
                    if (tenant.equals(r.key())) {
                        mine.add(r);
                    }
                }
            }
        }
        return mine;
    }

    private static void await(BooleanSupplier condition, Duration timeout, String what) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("timed out waiting for: " + what);
            }
            Thread.sleep(100);
        }
    }

    @Test
    @DisplayName("a call's event reaches the topic with the ledger's identifiers and none of the prompt")
    void callReachesTheTopic() throws Exception {
        String tenant = "tenant-relay-" + UUID.randomUUID();
        String secret = "ACCOUNT-HOLDER-" + UUID.randomUUID();
        Reply reply = chat(TestTokens.consumer(tenant), "r-" + UUID.randomUUID(),
                chatBody("Summarise the break for " + secret));
        assertEquals(200, reply.status());

        List<ConsumerRecord<String, byte[]>> records = read("gateway.calls.v1", tenant, 1, Duration.ofSeconds(30));
        assertEquals(1, records.size());
        ConsumerRecord<String, byte[]> record = records.get(0);
        String raw = new String(record.value(), StandardCharsets.UTF_8);
        JsonNode envelope = objectMapper.readTree(raw);
        assertEquals(tenant, record.key());
        assertEquals(reply.text("invocationId"), envelope.at("/payload/ledgerId").asText());
        assertEquals(reply.text("correlationId"), envelope.get("correlationId").asText());
        assertEquals("OK", envelope.at("/payload/status").asText());
        assertFalse(raw.contains(secret), "no prompt text on the topic");
        assertFalse(raw.contains("Summarise"), "no prompt text on the topic");

        await(() -> evidenceJdbc.queryForObject(
                "SELECT count(*) FROM outbox_event WHERE tenant_id = ? AND published_at IS NOT NULL",
                Integer.class, tenant) == 1, Duration.ofSeconds(10), "publish marker");
    }

    @Test
    @DisplayName("broker down: calls still succeed promptly, events wait unpoisoned, and are published on recovery")
    void brokerOutageDoesNotTouchServing() throws Exception {
        String tenant = "tenant-outage-" + UUID.randomUUID();
        String token = TestTokens.consumer(tenant);
        var docker = DockerClientFactory.instance().client();
        docker.pauseContainerCmd(KAFKA.getContainerId()).exec();
        try {
            for (int i = 0; i < 3; i++) {
                long start = System.nanoTime();
                Reply reply = chat(token, "o-" + UUID.randomUUID(), chatBody("call during the outage " + i));
                long millis = Duration.ofNanos(System.nanoTime() - start).toMillis();
                assertEquals(200, reply.status(), "serving does not depend on the broker");
                assertTrue(millis < 2_000, "and is not slowed by it: " + millis + " ms");
            }
            Thread.sleep(3_000); // several relay ticks against a dead broker
            Map<String, Object> rows = evidenceJdbc.queryForMap("""
                    SELECT count(*) AS total, count(*) FILTER (WHERE published_at IS NULL) AS pending,
                           max(publish_attempts) AS attempts
                      FROM outbox_event WHERE tenant_id = ?
                    """, tenant);
            assertEquals(3L, rows.get("total"));
            assertEquals(3L, rows.get("pending"), "nothing published while the broker is down");
            assertEquals(0, ((Number) rows.get("attempts")).intValue(), "an outage costs no attempts");
        } finally {
            docker.unpauseContainerCmd(KAFKA.getContainerId()).exec();
        }

        await(() -> evidenceJdbc.queryForObject(
                "SELECT count(*) FROM outbox_event WHERE tenant_id = ? AND published_at IS NULL",
                Integer.class, tenant) == 0, Duration.ofSeconds(60), "the backlog to drain after recovery");
        List<ConsumerRecord<String, byte[]>> records = read("gateway.calls.v1", tenant, 3, Duration.ofSeconds(30));
        assertTrue(records.size() >= 3, "all three events reached the topic");
        assertNull(evidenceJdbc.queryForObject(
                "SELECT max(last_error) FROM outbox_event WHERE tenant_id = ? AND published_at IS NULL",
                String.class, tenant));
        assertNotNull(records.get(0).headers().lastHeader("eventId"));
    }
}

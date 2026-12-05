// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.aggregator.support;

import com.explore.aigateway.aggregator.consume.EventConsumer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/**
 * One Postgres and one Kafka per JVM (started on first use, never stopped, reaped by Ryuk: no
 * {@code @Container}), and one application context for every aggregator IT, on topics unique to this run. Tests
 * keep out of each other's way by using their own tenant ids.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public abstract class AbstractAggregatorIT {

    protected static final ObjectMapper JSON = new ObjectMapper();
    protected static final String RUN = UUID.randomUUID().toString().substring(0, 8);
    protected static final String CALLS_TOPIC = "agg-test.calls." + RUN;
    protected static final String DLQ_TOPIC = "agg-test.calls.dlq." + RUN;

    private static final class Postgres {
        static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>(
                DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"))
                .withDatabaseName("aggregator").withUsername("aggregator").withPassword("aggregator");

        static {
            DB.start();
        }
    }

    private static final class Kafka {
        static final KafkaContainer BROKER = new KafkaContainer(DockerImageName.parse("apache/kafka:3.9.1"))
                .withStartupTimeout(Duration.ofMinutes(3));

        static {
            BROKER.start();
            Properties p = new Properties();
            p.put("bootstrap.servers", BROKER.getBootstrapServers());
            try (AdminClient admin = AdminClient.create(p)) {
                admin.createTopics(List.of(new NewTopic(CALLS_TOPIC, 3, (short) 1),
                        new NewTopic(DLQ_TOPIC, 1, (short) 1))).all().get(30, TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private static volatile KafkaProducer<String, byte[]> producer;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", Postgres.DB::getJdbcUrl);
        r.add("spring.datasource.username", Postgres.DB::getUsername);
        r.add("spring.datasource.password", Postgres.DB::getPassword);
        r.add("aggregator.kafka.bootstrap-servers", Kafka.BROKER::getBootstrapServers);
        r.add("aggregator.kafka.calls-topic", () -> CALLS_TOPIC);
        r.add("aggregator.kafka.dlq-topic", () -> DLQ_TOPIC);
        r.add("aggregator.kafka.group-id", () -> "agg-test-" + RUN);
        r.add("aggregator.kafka.send-timeout", () -> "5s");
        r.add("aggregator.consumer.event-backoff", () -> "50ms");
        r.add("aggregator.consumer.retry-budget", () -> "3");
        r.add("aggregator.consumer.poll-timeout", () -> "200ms");
        r.add("aggregator.security.issuer", () -> TestTokens.ISSUER);
        r.add("aggregator.security.audience", () -> TestTokens.AUDIENCE);
        r.add("aggregator.security.public-key-location", TestTokens::publicKeyLocation);
        r.add("aggregator.security.jwk-set-uri", () -> "");
    }

    @LocalServerPort
    protected int port;
    @Autowired
    protected JdbcClient jdbc;
    @Autowired
    protected EventConsumer consumer;

    protected record Reply(int status, JsonNode body) {
    }

    protected Reply get(String path, String token) {
        return send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET(), token);
    }

    protected Reply post(String path, String token, Object body) {
        String json;
        try {
            json = body == null ? "" : JSON.writeValueAsString(body);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(json)), token);
    }

    private Reply send(HttpRequest.Builder request, String token) {
        try {
            if (token != null) {
                request.header("Authorization", "Bearer " + token);
            }
            HttpResponse<String> response = HTTP.send(request.timeout(Duration.ofSeconds(20)).build(),
                    HttpResponse.BodyHandlers.ofString());
            JsonNode body = response.body() == null || response.body().isBlank() ? null : JSON.readTree(response.body());
            return new Reply(response.statusCode(), body);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    protected static synchronized void publish(String topic, String key, byte[] value) {
        if (producer == null) {
            Properties p = new Properties();
            p.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, Kafka.BROKER.getBootstrapServers());
            p.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
            p.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName());
            p.put(ProducerConfig.ACKS_CONFIG, "all");
            producer = new KafkaProducer<>(p);
        }
        try {
            producer.send(new ProducerRecord<>(topic, key, value)).get(15, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Every record on {@code topic}, read from the beginning without joining any group. */
    protected static List<ConsumerRecord<String, byte[]>> readAll(String topic) {
        Properties p = new Properties();
        p.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, Kafka.BROKER.getBootstrapServers());
        p.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        p.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        List<ConsumerRecord<String, byte[]>> all = new ArrayList<>();
        try (KafkaConsumer<String, byte[]> c = new KafkaConsumer<>(p)) {
            List<TopicPartition> tps = c.partitionsFor(topic).stream()
                    .map(i -> new TopicPartition(topic, i.partition())).toList();
            c.assign(tps);
            c.seekToBeginning(tps);
            var end = c.endOffsets(tps);
            long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (System.nanoTime() < deadline && tps.stream().anyMatch(tp -> c.position(tp) < end.get(tp))) {
                c.poll(Duration.ofMillis(200)).forEach(all::add);
            }
        }
        return all;
    }

    protected static String header(ConsumerRecord<String, byte[]> record, String name) {
        var h = record.headers().lastHeader(name);
        return h == null ? null : new String(h.value(), java.nio.charset.StandardCharsets.UTF_8);
    }

    /** Polls until the condition holds. Waits on state, not on a fixed sleep. */
    protected static void await(String what, Duration timeout, BooleanSupplier condition) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
        throw new AssertionError("Timed out waiting for " + what);
    }

    protected long processedCount(String tenant) {
        return jdbc.sql("SELECT count(*) FROM usage_agg.processed_event WHERE tenant_id = :t")
                .param("t", tenant).query(Long.class).single();
    }

    protected Map<String, Object> rollupTotals(String tenant) {
        return jdbc.sql("""
                SELECT coalesce(sum(calls),0) AS calls, coalesce(sum(actual_cost_usd),0) AS cost
                  FROM usage_agg.usage_rollup WHERE tenant_id = :t""").param("t", tenant).query().singleRow();
    }
}

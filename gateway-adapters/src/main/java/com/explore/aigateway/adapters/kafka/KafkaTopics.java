// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.kafka;

import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.TopicConfig;
import org.apache.kafka.common.errors.TopicExistsException;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * Creates the topics in EVENTS.md section 2 with their partition counts and retention, if they do not exist.
 * <p>
 * Explicit, because a broker that auto-creates topics gives them one partition and the broker's default
 * retention: per-tenant ordering still holds, but the DLQ would no longer outlive its source topic.
 * {@code gateway.budget.v1} is listed although nothing publishes to it yet (no budget threshold events are built).
 */
public final class KafkaTopics {

    public record Spec(String name, int partitions, Duration retention) {
    }

    public static final List<Spec> TOPICS = List.of(
            new Spec("gateway.calls.v1", 6, Duration.ofDays(7)),
            new Spec("gateway.budget.v1", 3, Duration.ofDays(14)),
            new Spec("gateway.prompt-lifecycle.v1", 1, Duration.ofDays(30)),
            new Spec("gateway.calls.v1.dlq", 3, Duration.ofDays(30)));

    private KafkaTopics() {
    }

    /** Returns the names created now; existing topics are left as they are. Fails if the broker is unreachable. */
    public static List<String> ensure(String bootstrapServers, short replicationFactor, Duration timeout) {
        Properties p = new Properties();
        p.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        p.put(AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, (int) timeout.toMillis());
        p.put(AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, (int) Math.min(timeout.toMillis(), 10_000));
        try (Admin admin = Admin.create(p)) {
            List<String> created = new java.util.ArrayList<>();
            for (Spec spec : TOPICS) {
                NewTopic topic = new NewTopic(spec.name(), spec.partitions(), replicationFactor)
                        .configs(Map.of(TopicConfig.RETENTION_MS_CONFIG, Long.toString(spec.retention().toMillis())));
                try {
                    admin.createTopics(List.of(topic)).all().get(timeout.toMillis(), TimeUnit.MILLISECONDS);
                    created.add(spec.name());
                } catch (ExecutionException e) {
                    if (!(e.getCause() instanceof TopicExistsException)) {
                        throw new IllegalStateException("Could not create topic " + spec.name(), e.getCause());
                    }
                }
            }
            return created;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted creating topics", e);
        } catch (java.util.concurrent.TimeoutException e) {
            throw new IllegalStateException("Broker did not answer in " + timeout, e);
        }
    }
}

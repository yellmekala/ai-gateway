// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.config;

import com.explore.aigateway.adapters.kafka.KafkaEventPublisher;
import com.explore.aigateway.core.outbox.OutboxRelay;
import com.explore.aigateway.core.outbox.OutboxRelayStore;
import com.explore.aigateway.core.outbox.OutboxRetention;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

/**
 * The outbox relay (Phase 8). Retention is always wired: it only ever deletes published rows, so with the relay
 * off it has nothing to do. The relay and its producer exist only when {@code gateway.outbox.relay.enabled} is
 * true, so a gateway with no broker never opens a Kafka connection and never waits on one at startup.
 */
@Configuration
public class OutboxWiring {

    @Bean
    OutboxRetention outboxRetention(GatewayProperties properties) {
        return new OutboxRetention(properties.outbox().retention().replayWindow());
    }

    @Configuration
    @ConditionalOnProperty(prefix = "gateway.outbox.relay", name = "enabled", havingValue = "true")
    static class Relay {

        @Bean(destroyMethod = "close")
        KafkaEventPublisher kafkaEventPublisher(GatewayProperties properties) {
            GatewayProperties.Outbox.Relay relay = properties.outbox().relay();
            if (relay.bootstrapServers() == null || relay.bootstrapServers().isBlank()) {
                throw new IllegalStateException(
                        "gateway.outbox.relay.enabled is true but gateway.outbox.relay.bootstrap-servers is empty");
            }
            return new KafkaEventPublisher(relay.bootstrapServers(), relay.sendTimeout());
        }

        @Bean
        OutboxRelay outboxRelay(OutboxRelayStore store, KafkaEventPublisher publisher, Clock clock,
                                GatewayProperties properties) {
            GatewayProperties.Outbox.Relay relay = properties.outbox().relay();
            return new OutboxRelay(store, publisher, clock, relay.batchSize(), relay.poisonThreshold());
        }
    }
}

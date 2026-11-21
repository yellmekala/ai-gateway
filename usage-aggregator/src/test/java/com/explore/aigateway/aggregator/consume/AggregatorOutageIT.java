// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.aggregator.consume;

import com.explore.aigateway.aggregator.support.AbstractAggregatorIT;
import com.explore.aigateway.aggregator.support.Events;
import com.explore.aigateway.aggregator.support.TestTokens;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Plan 8.6, aggregator side: with the consumer stopped the API still answers from what is stored, events published
 * meanwhile wait on the topic, and on restart the rollups catch up with nothing lost and nothing counted twice.
 * (The gateway side, serving while the broker is down, is proven by the gateway's KafkaRelayIT.)
 */
class AggregatorOutageIT extends AbstractAggregatorIT {

    @Test
    void rollupsCatchUpAfterTheConsumerWasDown() {
        String tenant = "tenant-outage-" + UUID.randomUUID().toString().substring(0, 6);
        Instant hour = Instant.now().truncatedTo(ChronoUnit.HOURS);
        String path = "/api/v1/usage/rollups?from=" + hour.minus(1, ChronoUnit.DAYS) + "&to=" + hour.plus(1, ChronoUnit.DAYS);

        publish(CALLS_TOPIC, tenant, Events.bytes(Events.call(tenant, UUID.randomUUID(), hour.plusSeconds(1), "OK", "0.00001000")));
        await("first applied", Duration.ofSeconds(30), () -> processedCount(tenant) == 1);

        consumer.stop();
        try {
            assertThat(consumer.isRunning()).isFalse();
            for (int i = 0; i < 4; i++) {
                publish(CALLS_TOPIC, tenant, Events.bytes(Events.call(tenant, UUID.randomUUID(), hour.plusSeconds(10 + i), "OK", "0.00001000")));
            }
            // Down, and still serving: the stored rollup answers, and is simply behind.
            var behind = get(path, TestTokens.consumer(tenant));
            assertThat(behind.status()).isEqualTo(200);
            assertThat(behind.body().get("calls").asLong()).isEqualTo(1);
        } finally {
            consumer.start();
        }

        await("rollup catches up", Duration.ofSeconds(30), () -> processedCount(tenant) == 5);
        var caughtUp = get(path, TestTokens.consumer(tenant));
        assertThat(caughtUp.body().get("calls").asLong()).isEqualTo(5);
        assertThat(caughtUp.body().get("actualCostUsd").decimalValue()).isEqualByComparingTo("0.00005000");
    }
}

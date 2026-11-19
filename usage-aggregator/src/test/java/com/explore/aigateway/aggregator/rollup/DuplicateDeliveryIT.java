// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.aggregator.rollup;

import com.explore.aigateway.aggregator.event.EventParser;
import com.explore.aigateway.aggregator.event.ParsedEvent;
import com.explore.aigateway.aggregator.support.AbstractAggregatorIT;
import com.explore.aigateway.aggregator.support.Events;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * At-least-once delivery with consumer deduplication: the same event arriving again, and arriving at the same
 * moment, is counted once. Postgres-backed, because the primary key is the guarantee and a fake would prove nothing.
 */
class DuplicateDeliveryIT extends AbstractAggregatorIT {

    @Autowired
    UsageEventProcessor processor;
    @Autowired
    EventParser parser;

    @Test
    void theSameEventDeliveredFiveTimesCountsOnce() {
        String tenant = "tenant-dup-" + UUID.randomUUID().toString().substring(0, 6);
        UUID id = UUID.randomUUID();
        byte[] event = Events.bytes(Events.call(tenant, id, Instant.now(), "OK", "0.00001234"));
        for (int i = 0; i < 5; i++) {
            publish(CALLS_TOPIC, tenant, event);
        }
        // A sixth, distinct event published after the duplicates: once it is counted, the duplicates before it have
        // been read (one partition per key keeps order), so the assertion below does not race the consumer.
        publish(CALLS_TOPIC, tenant, Events.bytes(Events.call(tenant, UUID.randomUUID(), Instant.now(), "OK", "0")));
        await("both distinct events applied", Duration.ofSeconds(30), () -> processedCount(tenant) == 2);

        var totals = rollupTotals(tenant);
        assertThat(((Number) totals.get("calls")).longValue()).isEqualTo(2);
        assertThat((BigDecimal) totals.get("cost")).isEqualByComparingTo("0.00001234");
    }

    @Test
    void concurrentDeliveriesOfOneEventApplyExactlyOnce() throws Exception {
        String tenant = "tenant-race-" + UUID.randomUUID().toString().substring(0, 6);
        ParsedEvent event = parser.parse(tenant,
                Events.bytes(Events.call(tenant, UUID.randomUUID(), Instant.now(), "OK", "0.00000100"))).orElseThrow();
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch go = new CountDownLatch(1);
            List<Future<UsageEventProcessor.Outcome>> results = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                Callable<UsageEventProcessor.Outcome> task = () -> {
                    go.await();
                    return processor.apply(event);
                };
                results.add(pool.submit(task));
            }
            go.countDown();
            long applied = 0;
            for (Future<UsageEventProcessor.Outcome> f : results) {
                if (f.get() == UsageEventProcessor.Outcome.APPLIED) {
                    applied++;
                }
            }
            assertThat(applied).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(((Number) rollupTotals(tenant).get("calls")).longValue()).isEqualTo(1);
    }

    @Test
    void aDeletedDedupeRowIsTheOnlyWayAnEventCountsTwice() {
        // Documents why dedupe retention must cover the source topic's retention: past it, a late duplicate would count.
        String tenant = "tenant-ret-" + UUID.randomUUID().toString().substring(0, 6);
        ParsedEvent event = parser.parse(tenant,
                Events.bytes(Events.call(tenant, UUID.randomUUID(), Instant.now(), "OK", "0"))).orElseThrow();
        assertThat(processor.apply(event)).isEqualTo(UsageEventProcessor.Outcome.APPLIED);
        assertThat(processor.apply(event)).isEqualTo(UsageEventProcessor.Outcome.DUPLICATE);
        processor.deleteProcessedBefore(Instant.now().plusSeconds(60), 10_000);
        assertThat(processor.apply(event)).isEqualTo(UsageEventProcessor.Outcome.APPLIED);
    }
}

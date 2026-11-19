// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.aggregator.ops;

import com.explore.aigateway.aggregator.config.AggregatorProperties;
import com.explore.aigateway.aggregator.rollup.UsageEventProcessor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;

/** Drops processed ids older than the source topic's retention, in bounded batches. */
@Component
public class ProcessedEventRetentionJob {

    private static final Logger log = LoggerFactory.getLogger(ProcessedEventRetentionJob.class);
    private static final int BATCH = 5_000;

    private final UsageEventProcessor processor;
    private final AggregatorProperties properties;
    private final Clock clock;

    public ProcessedEventRetentionJob(UsageEventProcessor processor, AggregatorProperties properties, Clock clock) {
        this.processor = processor;
        this.properties = properties;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${aggregator.dedupe.cleanup-interval}")
    void run() {
        try {
            int deleted = processor.deleteProcessedBefore(clock.instant().minus(properties.dedupe().retention()), BATCH);
            if (deleted > 0) {
                log.info("Dropped {} processed event ids past the dedupe window", deleted);
            }
        } catch (RuntimeException e) {
            log.warn("Dedupe cleanup failed: {}", e.getClass().getSimpleName());
        }
    }
}

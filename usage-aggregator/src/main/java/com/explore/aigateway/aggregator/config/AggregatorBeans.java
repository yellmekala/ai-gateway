// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.aggregator.config;

import com.explore.aigateway.aggregator.event.EventParser;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

@Configuration
class AggregatorBeans {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    EventParser eventParser() {
        return new EventParser();
    }
}

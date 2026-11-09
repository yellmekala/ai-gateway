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

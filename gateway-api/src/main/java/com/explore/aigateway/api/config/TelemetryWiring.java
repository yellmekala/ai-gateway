// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.config;

import com.explore.aigateway.api.telemetry.InvocationTracing;
import io.micrometer.common.KeyValue;
import io.micrometer.common.KeyValues;
import io.micrometer.observation.ObservationPredicate;
import io.micrometer.tracing.Tracer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.server.observation.DefaultServerRequestObservationConvention;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.http.server.observation.ServerRequestObservationConvention;

/**
 * Phase 10 telemetry wiring: the invocation tracer, and two decisions about what the framework's own instrumentation
 * may record. Metric and span content rules are in {@link InvocationTracing} and {@code InvocationMetrics}.
 */
@Configuration(proxyBeanMethods = false)
public class TelemetryWiring {

    /** The invocation spans. Without a tracer (tracing disabled), a no-op one: the code path is the same. */
    @Bean
    InvocationTracing invocationTracing(ObjectProvider<Tracer> tracer) {
        return new InvocationTracing(tracer.getIfAvailable(() -> Tracer.NOOP));
    }

    /**
     * Drops observations that would flood traces without explaining a call: the security filter chain's internal
     * steps (several spans per request) and scheduled jobs (the outbox relay runs every second). Both kinds also lose
     * their framework timers; the jobs have their own counters.
     */
    @Bean
    ObservationPredicate gatewayObservationFilter() {
        return (name, context) -> !name.startsWith("spring.security.") && !"tasks.scheduled.execution".equals(name);
    }

    /**
     * Server spans carry the route template, never the concrete path. A path can hold an invocation id or a prompt
     * id; the template ({@code /api/v1/invocations/{id}}) says which endpoint without saying which record. The low
     * cardinality keys, which also become the {@code http.server.requests} tags, are unchanged.
     */
    @Bean
    ServerRequestObservationConvention redactedServerRequestConvention() {
        return new DefaultServerRequestObservationConvention() {
            @Override
            public KeyValues getHighCardinalityKeyValues(ServerRequestObservationContext context) {
                return KeyValues.of(KeyValue.of("http.url", uri(context).getValue()));
            }
        };
    }
}

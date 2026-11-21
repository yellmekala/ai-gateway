// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.aggregator.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * Everything the aggregator reads from configuration, validated at startup.
 * <p>
 * {@code consumer.enabled} exists so the application can start with no broker (health, the rollup API over what is
 * already stored) and so tests can run the consumer by hand. {@code consumer.retryBudget} counts only failures
 * that belong to one event; a database outage is retried without limit, because it is not the event's fault and
 * dead-lettering a backlog because Postgres restarted would be a self-inflicted outage.
 */
@Validated
@ConfigurationProperties(prefix = "aggregator")
public record AggregatorProperties(@Valid @NotNull Kafka kafka,
                                   @Valid @NotNull Consumer consumer,
                                   @Valid @NotNull Dedupe dedupe,
                                   @Valid @NotNull Security security,
                                   @NotBlank String alertOwner) {

    public record Kafka(@NotBlank String bootstrapServers, @NotBlank String groupId, @NotBlank String callsTopic,
                        @NotBlank String dlqTopic, @NotNull Duration sendTimeout) {
    }

    public record Consumer(boolean enabled, @Min(1) @Max(20) int retryBudget, @NotNull Duration eventBackoff,
                           @NotNull Duration outageBackoffMax, @NotNull Duration pollTimeout) {
    }

    /** Keep processed ids at least as long as the source topic keeps events, or a late duplicate would count twice. */
    public record Dedupe(@NotNull Duration retention, @NotNull Duration cleanupInterval) {
    }

    public record Security(@NotBlank String issuer, @NotBlank String audience, String jwkSetUri,
                           String publicKeyLocation, @NotNull Duration clockSkew) {
    }
}

// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.config;

import com.explore.aigateway.adapters.egress.EgressPolicy;
import com.explore.aigateway.adapters.persistence.partition.LedgerPartitionMaintenance;
import com.explore.aigateway.adapters.provider.bedrock.BedrockModelProvider;
import com.explore.aigateway.adapters.provider.bedrock.BedrockSettings;
import com.explore.aigateway.adapters.provider.openai.OpenAiModelProvider;
import com.explore.aigateway.adapters.provider.openai.OpenAiSettings;
import com.explore.aigateway.adapters.provider.stub.StubModelProvider;
import com.explore.aigateway.api.invocation.ProviderRegistry;
import com.explore.aigateway.core.catalogue.ModelCatalogue;
import com.explore.aigateway.core.idempotency.IdempotencyPolicy;
import com.explore.aigateway.core.provider.ModelProvider;
import com.explore.aigateway.core.provider.ProviderExecutor;
import com.explore.aigateway.core.routing.ModelRouter;
import com.explore.aigateway.core.tokens.TokenEstimator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

import javax.sql.DataSource;
import java.time.Clock;
import java.util.List;

/**
 * Builds core's plain-Java policies as beans. Core carries no annotations, so this is the one place
 * that decides how they are configured.
 * <p>
 * Provider wiring is by profile. The default profile has the stub and nothing else, so a fresh clone
 * runs with no key and no spend. {@code real-provider} wires OpenAI and leaves the stub out, so its
 * failure-injection directives cannot reach a deployment that bills.
 */
@Configuration
public class CoreWiring {

    /**
     * One virtual thread per stream writer. A stream spends nearly all its life waiting on a socket, which is what
     * virtual threads are for; the bounds that matter are elsewhere (the tenant's concurrency cap, the model's
     * bulkhead, the stream's buffer and maximum duration). Closed on shutdown, which waits for streams to finish.
     */
    @Bean(destroyMethod = "close")
    java.util.concurrent.ExecutorService streamExecutor() {
        return java.util.concurrent.Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("stream-writer-", 0).factory());
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    IdempotencyPolicy idempotencyPolicy(GatewayProperties properties) {
        return new IdempotencyPolicy(properties.idempotency().claimTtl());
    }

    @Bean
    @Profile("!real-provider")
    ModelProvider stubModelProvider() {
        return new StubModelProvider();
    }

    @Bean
    @Profile("real-provider")
    ModelProvider openAiModelProvider(GatewayProperties properties, EgressPolicy egress) {
        GatewayProperties.Openai openai = properties.openai();
        if (openai == null) {
            throw new IllegalStateException("profile real-provider needs gateway.openai settings");
        }
        // A fixed destination, checked before any client exists: a bad base URL stops the start.
        egress.requireAllowed(openai.baseUrl());
        return new OpenAiModelProvider(new OpenAiSettings(openai.baseUrl(), openai.apiKey(), openai.connectTimeout(),
                openai.readTimeout()));
    }

    /**
     * Phase 11.1. Added next to the stub or OpenAI, never instead of them: routing chooses by catalogue row. The
     * endpoint (derived from the region, or the test fake) passes the same egress check as OpenAI's base URL.
     */
    @Bean
    @Profile("bedrock")
    ModelProvider bedrockModelProvider(GatewayProperties properties, EgressPolicy egress) {
        GatewayProperties.Bedrock bedrock = properties.bedrock();
        if (bedrock == null) {
            throw new IllegalStateException("profile bedrock needs gateway.bedrock settings");
        }
        java.net.URI endpoint = bedrock.endpoint() == null || bedrock.endpoint().isBlank()
                ? null : java.net.URI.create(bedrock.endpoint());
        BedrockSettings settings = new BedrockSettings(bedrock.region(), endpoint, bedrock.connectTimeout(),
                bedrock.readTimeout());
        egress.requireAllowed(settings.baseUrl());
        return new BedrockModelProvider(settings);
    }

    @Bean
    ProviderRegistry providerRegistry(List<ModelProvider> providers) {
        return new ProviderRegistry(providers);
    }

    @Bean
    TokenEstimator tokenEstimator() {
        return new TokenEstimator();
    }

    @Bean
    ModelRouter modelRouter(ModelCatalogue catalogue, GatewayProperties properties, ProviderRegistry registry,
                            TokenEstimator estimator) {
        return new ModelRouter(catalogue, properties.routing().models(), registry.ids(), estimator);
    }

    @Bean
    ProviderExecutor providerExecutor(GatewayProperties properties) {
        return new ProviderExecutor(new ProviderExecutor.RetryPolicy(properties.provider().maxAttempts(),
                properties.provider().retryBackoff(), properties.provider().callDeadline()),
                ProviderExecutor.Sleeper.THREAD);
    }

    @Bean
    LedgerPartitionMaintenance ledgerPartitionMaintenance(DataSource dataSource, Clock clock,
                                                          GatewayProperties properties) {
        return new LedgerPartitionMaintenance(dataSource, clock, properties.ledger().partitionMonthsAhead());
    }
}

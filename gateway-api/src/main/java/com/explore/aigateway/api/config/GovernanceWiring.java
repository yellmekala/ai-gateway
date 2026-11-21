// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.config;

import com.explore.aigateway.adapters.cache.AesGcmCipher;
import com.explore.aigateway.adapters.cache.PgVectorSemanticCache;
import com.explore.aigateway.adapters.cache.TieredResponseCache;
import com.explore.aigateway.adapters.embedding.HashingEmbeddingProvider;
import com.explore.aigateway.adapters.provider.openai.OpenAiEmbeddingProvider;
import com.explore.aigateway.adapters.provider.openai.OpenAiSettings;
import com.explore.aigateway.adapters.redis.RedisBudgetProjection;
import com.explore.aigateway.adapters.redis.RedisConnector;
import com.explore.aigateway.api.invocation.Governance;
import com.explore.aigateway.api.resilience.ModelGuards;
import com.explore.aigateway.adapters.egress.EgressPolicy;
import com.explore.aigateway.core.audit.AuditStore;
import com.explore.aigateway.core.security.RequestScreen;
import com.explore.aigateway.core.sensitivity.SensitivityClassifier;
import com.explore.aigateway.core.security.SecurityAuditStore;
import com.explore.aigateway.core.budget.BudgetGate;
import com.explore.aigateway.core.budget.BudgetLimit;
import com.explore.aigateway.core.budget.BudgetProjection;
import com.explore.aigateway.core.budget.BudgetReconciler;
import com.explore.aigateway.core.budget.BudgetStore;
import com.explore.aigateway.core.cache.EmbeddingProvider;
import com.explore.aigateway.core.cache.ResponseCache;
import com.explore.aigateway.core.cache.SemanticCache;
import com.explore.aigateway.core.cache.SemanticCachePolicy;
import com.explore.aigateway.core.concurrency.TenantConcurrencyLimiter;
import com.explore.aigateway.core.idempotency.IdempotencyStore;
import com.explore.aigateway.core.invocation.TaskClass;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.time.Instant;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** Phase 4: budget, caches, embeddings and resilience, assembled from core policy and adapters. */
@Configuration
public class GovernanceWiring {

    private static final Logger log = LoggerFactory.getLogger(GovernanceWiring.class);

    @Bean(destroyMethod = "close")
    @Qualifier("budgetRedis")
    RedisConnector budgetRedis(GatewayProperties p) {
        return new RedisConnector(p.redis().budgetUrl(), p.redis().commandTimeout());
    }

    @Bean(destroyMethod = "close")
    @Qualifier("cacheRedis")
    RedisConnector cacheRedis(GatewayProperties p) {
        return new RedisConnector(p.redis().cacheUrl(), p.redis().commandTimeout());
    }

    @Bean
    BudgetProjection budgetProjection(@Qualifier("budgetRedis") RedisConnector redis) {
        return new RedisBudgetProjection(redis);
    }

    @Bean
    BudgetGate budgetGate(BudgetStore store, BudgetProjection projection, GatewayProperties p) {
        GatewayProperties.Budget b = p.budget();
        BudgetLimit defaults = new BudgetLimit("default", b.defaultTokenLimit(), b.defaultCostCeilingUsd(),
                b.windowSeconds(), b.defaultEnforcement(), "config", Instant.EPOCH);
        return new BudgetGate(store, projection, defaults, b.reservationTtl());
    }

    @Bean
    BudgetReconciler budgetReconciler(BudgetGate gate, BudgetStore store, IdempotencyStore idempotency,
                                      AuditStore audit, GatewayProperties p, PlatformTransactionManager tm) {
        TransactionTemplate tx = new TransactionTemplate(tm);
        GatewayProperties.Budget b = p.budget();
        return new BudgetReconciler(gate, store, idempotency, audit, b.projectionGrace(), b.unknownPolicyWindow(),
                b.staleClaimAfter(), work -> tx.executeWithoutResult(status -> work.run()));
    }

    @Bean
    AesGcmCipher cacheCipher(GatewayProperties p) {
        String key = p.cache().encryptionKey();
        if (key == null || key.isBlank()) {
            log.warn("gateway.cache.encryption-key is not set: using a random key for this process. "
                    + "Cached entries will not survive a restart. Set GATEWAY_CACHE_KEY outside local runs.");
            return AesGcmCipher.ephemeral();
        }
        return AesGcmCipher.fromBase64(key);
    }

    @Bean
    ResponseCache responseCache(@Qualifier("cacheRedis") RedisConnector redis, AesGcmCipher cipher,
                                GatewayProperties p) {
        return new TieredResponseCache(redis, cipher, p.cache().l1Ttl(), p.cache().l1MaxEntries(), p.cache().l2Ttl());
    }

    @Bean
    PgVectorSemanticCache semanticCache(DataSource dataSource, PlatformTransactionManager tm, AesGcmCipher cipher,
                                        GatewayProperties p) {
        return new PgVectorSemanticCache(dataSource, tm, cipher, p.cache().semantic().efSearch());
    }

    @Bean
    @Profile("!real-provider")
    EmbeddingProvider hashingEmbeddings() {
        return new HashingEmbeddingProvider();
    }

    @Bean
    @Profile("real-provider")
    EmbeddingProvider openAiEmbeddings(GatewayProperties p, EgressPolicy egress) {
        GatewayProperties.Openai o = p.openai();
        egress.requireAllowed(o.baseUrl());
        return new OpenAiEmbeddingProvider(new OpenAiSettings(o.baseUrl(), o.apiKey(), o.connectTimeout(),
                o.readTimeout()));
    }

    @Bean
    SemanticCachePolicy semanticCachePolicy(GatewayProperties p) {
        GatewayProperties.Semantic s = p.cache().semantic();
        Map<String, Set<TaskClass>> optIns = new HashMap<>();
        if (s.optIns() != null) {
            s.optIns().forEach((tenant, classes) -> optIns.put(tenant,
                    classes == null || classes.isEmpty() ? Set.of() : EnumSet.copyOf(classes)));
        }
        return new SemanticCachePolicy(optIns, s.defaultThreshold(), s.thresholds() == null ? Map.of() : s.thresholds());
    }

    @Bean
    TenantConcurrencyLimiter tenantConcurrencyLimiter(GatewayProperties p) {
        return new TenantConcurrencyLimiter(p.resilience().tenantMaxConcurrent());
    }

    @Bean
    ModelGuards modelGuards(GatewayProperties p, io.micrometer.core.instrument.MeterRegistry meters) {
        ModelGuards guards = new ModelGuards(p.resilience());
        guards.bindTo(meters);
        return guards;
    }

    @Bean
    Governance governance(BudgetGate gate, BudgetStore store, ResponseCache cache, SemanticCache semanticCache,
                          EmbeddingProvider embeddings, SemanticCachePolicy policy, TenantConcurrencyLimiter limiter,
                          ModelGuards guards, GatewayProperties p, RequestScreen screen,
                          com.explore.aigateway.core.ratelimit.RateLimiterPort rateLimiter, SecurityAuditStore securityAudit,
                          SensitivityClassifier sensitivity) {
        return new Governance(gate, store, cache, semanticCache, embeddings, policy, p.cache().semantic().ttl(),
                limiter, guards, p.provider().callDeadline(), screen, rateLimiter, securityAudit, p.streaming(),
                sensitivity);
    }
}

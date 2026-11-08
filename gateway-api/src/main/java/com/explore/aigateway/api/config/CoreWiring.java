package com.explore.aigateway.api.config;

import com.explore.aigateway.adapters.persistence.partition.LedgerPartitionMaintenance;
import com.explore.aigateway.adapters.provider.stub.StubModelProvider;
import com.explore.aigateway.core.idempotency.IdempotencyPolicy;
import com.explore.aigateway.core.provider.ModelProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.sql.DataSource;
import java.time.Clock;

/**
 * Builds core's plain-Java policies as beans. Core carries no annotations, so this is the one place
 * that decides how they are configured.
 */
@Configuration
public class CoreWiring {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    IdempotencyPolicy idempotencyPolicy(GatewayProperties properties) {
        return new IdempotencyPolicy(properties.idempotency().claimTtl());
    }

    /** Phase 1 has exactly one provider, and it is the stub. Real providers arrive in Phase 3. */
    @Bean
    ModelProvider stubModelProvider() {
        return new StubModelProvider();
    }

    @Bean
    LedgerPartitionMaintenance ledgerPartitionMaintenance(DataSource dataSource, Clock clock,
                                                          GatewayProperties properties) {
        return new LedgerPartitionMaintenance(dataSource, clock, properties.ledger().partitionMonthsAhead());
    }
}

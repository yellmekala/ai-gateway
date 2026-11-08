package com.explore.aigateway.api.ops;

import com.explore.aigateway.core.provider.ModelProvider;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Readiness needs at least one usable provider, never all of them.
 * <p>
 * Requiring every provider would turn a planned failover into an outage: one provider down would
 * pull every replica out of the load balancer even though the others can serve. Phase 4 refines
 * "usable" to "policy-eligible with a closed circuit"; Phase 1 has the stub, which is always usable.
 * Contributes to the readiness group only (see application.yml), never to liveness.
 */
@Component("providers")
public class ProviderReadinessIndicator implements HealthIndicator {

    private final List<ModelProvider> providers;

    public ProviderReadinessIndicator(List<ModelProvider> providers) {
        this.providers = providers;
    }

    @Override
    public Health health() {
        if (providers.isEmpty()) {
            return Health.down().withDetail("reason", "no provider configured").build();
        }
        return Health.up().withDetail("available", providers.size()).build();
    }
}

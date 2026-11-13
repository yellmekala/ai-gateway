package com.explore.aigateway.api.config;

import com.explore.aigateway.adapters.egress.EgressPolicy;
import com.explore.aigateway.core.ratelimit.TenantRateLimiter;
import com.explore.aigateway.core.security.CaptureGuard;
import com.explore.aigateway.core.security.InjectionClassifier;
import com.explore.aigateway.core.security.Masker;
import com.explore.aigateway.core.security.PatternDetector;
import com.explore.aigateway.core.security.RequestScreen;
import com.explore.aigateway.core.security.RiskPolicy;
import com.explore.aigateway.core.sensitivity.DataSensitivity;
import com.explore.aigateway.core.sensitivity.SensitivityClassifier;
import com.explore.aigateway.core.sensitivity.SensitivityPolicy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Phase 5 controls as beans: screening (detect, classify, mask), per-tenant rate limiting, the egress
 * allow-list and the debug-capture gate. Core holds the logic; this decides how it is configured.
 */
@Configuration
public class SecurityWiring {

    @Bean
    RequestScreen requestScreen(GatewayProperties properties) {
        GatewayProperties.Risk risk = properties.risk();
        Map<String, RiskPolicy.Thresholds> perTenant = new HashMap<>();
        if (risk.tenants() != null) {
            risk.tenants().forEach((tenant, t) ->
                    perTenant.put(tenant, new RiskPolicy.Thresholds(t.annotateAt(), t.blockAt())));
        }
        RiskPolicy policy = new RiskPolicy(new RiskPolicy.Thresholds(risk.annotateAt(), risk.blockAt()), perTenant);
        return new RequestScreen(new Masker(new PatternDetector()), new InjectionClassifier(), policy);
    }

    @Bean
    SensitivityClassifier sensitivityClassifier(GatewayProperties properties) {
        GatewayProperties.Sensitivity s = properties.sensitivity();
        if (s == null) {
            return new SensitivityClassifier(SensitivityPolicy.none());
        }
        return new SensitivityClassifier(new SensitivityPolicy(
                s.defaultMinimum() == null ? DataSensitivity.PUBLIC : s.defaultMinimum(), s.tenants()));
    }

    @Bean
    TenantRateLimiter tenantRateLimiter(GatewayProperties properties) {
        GatewayProperties.RateLimit rl = properties.rateLimit();
        Map<String, TenantRateLimiter.Limit> perTenant = new HashMap<>();
        if (rl.tenants() != null) {
            rl.tenants().forEach((tenant, l) ->
                    perTenant.put(tenant, new TenantRateLimiter.Limit(l.requestsPerSecond(), l.burst())));
        }
        return new TenantRateLimiter(new TenantRateLimiter.Limit(rl.requestsPerSecond(), rl.burst()), perTenant,
                System::nanoTime);
    }

    @Bean
    EgressPolicy egressPolicy(GatewayProperties properties) {
        GatewayProperties.Egress egress = properties.egress();
        return new EgressPolicy(Set.copyOf(egress.allowedHosts()), egress.allowLoopbackHttp());
    }

    /**
     * Constructing this bean is the check. If capture is enabled without every control, the exception
     * stops the application context, so the process never starts serving.
     */
    @Bean
    CaptureGate captureGate(GatewayProperties properties, Environment environment) {
        GatewayProperties.DebugCapture c = properties.debugCapture();
        Set<String> profiles = Set.of(environment.getActiveProfiles());
        CaptureGuard.requireSafe(new CaptureGuard.Settings(c.enabled(),
                c.approvedProfiles() == null ? Set.of() : Set.copyOf(c.approvedProfiles()), c.syntheticDataOnly(),
                c.encryptionKey() != null && !c.encryptionKey().isBlank(), c.retention(), c.accessAudit()), profiles);
        return new CaptureGate(c.enabled());
    }

    /** Whether capture is on, for any future writer to ask. Present only if the guard passed. */
    public record CaptureGate(boolean enabled) {
    }
}

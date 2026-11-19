// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.security;

import com.explore.aigateway.api.GatewayApplication;
import com.explore.aigateway.api.support.AbstractApiIT;
import com.explore.aigateway.api.support.TestTokens;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 5.5, the startup half. The unit test ({@code CaptureGuardTest}) proves the rules; this proves
 * the application actually refuses to start when debug capture is enabled in an environment that is
 * not approved, by starting it for real against the test database.
 */
@DisplayName("Debug capture refuses to start outside approved environments (plan 5.5)")
class CaptureStartupIT extends AbstractApiIT {

    /**
     * Command-line style arguments, because they outrank application.yml. Builder "properties" are the
     * lowest-priority defaults and the yml's own placeholders would silently win over them.
     */
    private static String[] args(Map<String, Object> props) {
        return props.entrySet().stream().map(e -> "--" + e.getKey() + "=" + e.getValue()).toArray(String[]::new);
    }

    private static Map<String, Object> baseProperties() {
        return Map.ofEntries(
                Map.entry("server.port", "0"),
                Map.entry("spring.datasource.url", POSTGRES.getJdbcUrl()),
                Map.entry("spring.datasource.username", POSTGRES.getUsername()),
                Map.entry("spring.datasource.password", POSTGRES.getPassword()),
                Map.entry("gateway.security.issuer", TestTokens.ISSUER),
                Map.entry("gateway.security.audience", TestTokens.AUDIENCE),
                Map.entry("gateway.security.public-key-location", TestTokens.publicKeyLocation()),
                Map.entry("gateway.security.jwk-set-uri", ""),
                Map.entry("gateway.redis.budget-url", redisUrl()),
                Map.entry("gateway.redis.cache-url", redisUrl()),
                Map.entry("gateway.budget.reconcile-interval", "1h"),
                Map.entry("spring.main.banner-mode", "off"));
    }

    private static Throwable rootCause(Throwable t) {
        Throwable cause = t;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return cause;
    }

    @Test
    @DisplayName("capture enabled under a profile that is not approved: the application context fails to start")
    void refusedOutsideApprovedProfiles() {
        Map<String, Object> props = new java.util.HashMap<>(baseProperties());
        props.put("gateway.debug-capture.enabled", "true");
        props.put("gateway.debug-capture.synthetic-data-only", "true");
        props.put("gateway.debug-capture.encryption-key", "present");
        props.put("gateway.debug-capture.retention", "1h");
        props.put("gateway.debug-capture.access-audit", "true");

        Throwable failure = assertThrows(Throwable.class, () -> new SpringApplicationBuilder(GatewayApplication.class)
                .profiles("production-like")
                .run(args(props)));

        String message = rootCause(failure).getMessage();
        assertTrue(message.contains("Debug capture is enabled without its controls"), message);
        assertTrue(message.contains("approved-profiles"), message);
    }

    @Test
    @DisplayName("capture enabled with no controls at all: every missing control is named in the failure")
    void refusedWithoutControls() {
        Map<String, Object> props = new java.util.HashMap<>(baseProperties());
        props.put("gateway.debug-capture.enabled", "true");

        Throwable failure = assertThrows(Throwable.class, () -> new SpringApplicationBuilder(GatewayApplication.class)
                .profiles("it")
                .run(args(props)));

        String message = rootCause(failure).getMessage();
        for (String control : new String[]{"synthetic-data-only", "encryption-key", "access-audit"}) {
            assertTrue(message.contains(control), message);
        }
    }

    @Test
    @DisplayName("capture off (the default): the same application starts, so the gate costs nothing when unused")
    void offStartsNormally() {
        try (ConfigurableApplicationContext ctx = new SpringApplicationBuilder(GatewayApplication.class)
                .profiles("it")
                .run(args(baseProperties()))) {
            assertNotNull(ctx.getBean(com.explore.aigateway.api.config.SecurityWiring.CaptureGate.class));
            assertTrue(!ctx.getBean(com.explore.aigateway.api.config.SecurityWiring.CaptureGate.class).enabled());
        }
    }
}

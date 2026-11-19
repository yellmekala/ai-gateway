// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * The only deployable until Phase 8.
 * <p>
 * Component scanning covers the adapters package as well, because adapters are Spring components
 * that implement core's ports. Core itself has no annotations to scan.
 */
@SpringBootApplication(scanBasePackages = "com.explore.aigateway")
@EnableJpaRepositories(basePackages = "com.explore.aigateway.adapters.persistence")
@EntityScan(basePackages = "com.explore.aigateway.adapters.persistence")
@ConfigurationPropertiesScan
@EnableScheduling
public class GatewayApplication {

    public static void main(String[] args) {
        SpringApplication.run(GatewayApplication.class, args);
    }
}

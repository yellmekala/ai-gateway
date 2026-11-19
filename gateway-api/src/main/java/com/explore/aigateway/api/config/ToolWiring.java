// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.config;

import com.explore.aigateway.core.tools.AgentRunLimits;
import com.explore.aigateway.core.tools.AgentRunStore;
import com.explore.aigateway.core.tools.ToolAllowList;
import com.explore.aigateway.core.tools.ToolGovernance;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Tool-calling controls (D1.3.1, ADR-24): the per-client allow-list and the per-run limits, from
 * {@link ToolProperties}, with the Postgres run counters. Nothing here runs a tool.
 */
@Configuration
public class ToolWiring {

    @Bean
    ToolGovernance toolGovernance(ToolProperties properties, AgentRunStore runs) {
        return new ToolGovernance(new ToolAllowList(properties.clients()),
                new AgentRunLimits(properties.maxSteps(), properties.maxTokens()), runs);
    }
}

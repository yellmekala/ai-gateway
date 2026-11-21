// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.comparison;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Plan 11.9, the Bedrock half, against real Bedrock. <b>Costs money and needs AWS credentials with model access to
 * Amazon Nova Micro in us-east-1.</b> Tagged {@code bedrock} (excluded by default) and skipped unless
 * {@code AWS_REGION} is set, so no build reaches AWS by accident. Credentials come from the default chain (environment
 * or profile), never from this repository. Not run in Phase 11: offline first, by decision.
 */
@Tag("bedrock")
@EnabledIfEnvironmentVariable(named = "AWS_REGION", matches = ".+",
        disabledReason = "Set AWS_REGION and AWS credentials to run the live Bedrock comparison (costs money)")
@ActiveProfiles("bedrock")
@DisplayName("Provider comparison: Bedrock, live (plan 11.9, opt-in)")
class BedrockComparisonIT extends ProviderComparisonRun {

    @DynamicPropertySource
    static void live(DynamicPropertyRegistry registry) {
        registry.add("gateway.routing.models", () -> "bedrock-nova-micro");
        registry.add("gateway.egress.allowed-hosts", () -> "bedrock-runtime.us-east-1.amazonaws.com");
        registry.add("gateway.egress.allow-loopback-http", () -> "false");
    }

    @Override
    protected boolean fake() {
        return false;
    }
}

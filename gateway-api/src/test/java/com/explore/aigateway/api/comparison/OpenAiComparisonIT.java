// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.comparison;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.context.ActiveProfiles;

/**
 * Plan 11.9, the OpenAI half: the same six questions through {@code openai-gpt-4o-mini}. Costs money. Tagged
 * {@code openai} and skipped without {@code OPENAI_API_KEY}, exactly like {@code LiveRunIT}.
 */
@Tag("openai")
@EnabledIfEnvironmentVariable(named = "OPENAI_API_KEY", matches = ".+",
        disabledReason = "Set OPENAI_API_KEY to run the OpenAI half of the comparison (costs money)")
@ActiveProfiles("real-provider")
@DisplayName("Provider comparison: OpenAI, live (plan 11.9, opt-in)")
class OpenAiComparisonIT extends ProviderComparisonRun {

    @Override
    protected boolean fake() {
        return false;
    }
}

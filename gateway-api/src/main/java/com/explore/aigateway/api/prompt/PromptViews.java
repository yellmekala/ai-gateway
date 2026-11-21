// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.prompt;

import com.explore.aigateway.core.invocation.GenerationSettings;
import com.explore.aigateway.core.prompt.PromotionDecision;
import com.explore.aigateway.core.prompt.PromptStatus;
import com.explore.aigateway.core.prompt.PromptVersion;
import com.explore.aigateway.core.prompt.VariableSpec;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.List;

/** Response shapes for the registry. Lists carry metadata only; text is on the single-version read. */
final class PromptViews {

    private PromptViews() {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record VersionSummary(String promptId, int version, String checksum, PromptStatus status, String createdBy,
                          Instant createdAt, Instant activatedAt) {

        static VersionSummary of(PromptVersion v) {
            return new VersionSummary(v.promptId(), v.version(), v.checksum(), v.status(), v.createdBy(),
                    v.createdAt(), v.activatedAt());
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record VersionDetail(String promptId, int version, String checksum, PromptStatus status, String createdBy,
                         Instant createdAt, Instant activatedAt, String systemPrompt, String userTemplate,
                         List<VariableSpec> variables, GenerationSettings settings) {

        static VersionDetail of(PromptVersion v) {
            return new VersionDetail(v.promptId(), v.version(), v.checksum(), v.status(), v.createdBy(),
                    v.createdAt(), v.activatedAt(), v.definition().systemPrompt(), v.definition().userTemplate(),
                    v.definition().variables().variables(), v.definition().settings());
        }

        @Override
        public String toString() {
            return "VersionDetail[promptId=" + promptId + ", version=" + version + ", text=<redacted>]";
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Promotion(String promptId, int activeVersion, Integer previousVersion, PromotionDecision.Kind action,
                     java.util.UUID evalRunId) {
    }
}

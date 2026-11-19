// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.prompt;

import com.explore.aigateway.api.chat.ChatRequest;
import com.explore.aigateway.core.prompt.PromptDefinition;
import com.explore.aigateway.core.prompt.VariableSchema;
import com.explore.aigateway.core.prompt.VariableSpec;
import com.explore.aigateway.core.prompt.VariableType;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * Body of {@code POST /api/v1/prompts}. Registers a new version; there is no endpoint that edits
 * one. Bean Validation covers sizes; the registry rules (template grammar, declared variables,
 * static system prompt) live in core and run when the definition is built.
 */
public record RegisterPromptRequest(@NotBlank @Size(max = 128) String promptId,
                                    @Size(max = 16_000) String systemPrompt,
                                    @NotBlank @Size(max = 32_000) String userTemplate,
                                    @Size(max = 32) List<@Valid @NotNull VariableInput> variables,
                                    @Valid ChatRequest.Settings settings) {

    public record VariableInput(@NotBlank @Size(max = 64) String name,
                                @NotNull VariableType type,
                                boolean required,
                                Integer maxLength,
                                @Size(max = 50) List<@NotBlank @Size(max = 64) String> allowedValues) {
    }

    PromptDefinition toDefinition() {
        List<VariableSpec> specs = variables == null ? List.of() : variables.stream()
                .map(v -> new VariableSpec(v.name(), v.type(), v.required(), v.maxLength(), v.allowedValues()))
                .toList();
        return new PromptDefinition(promptId, systemPrompt, userTemplate, new VariableSchema(specs),
                settings == null ? null : settings.toSettings());
    }

    @Override
    public String toString() {
        return "RegisterPromptRequest[promptId=" + promptId + ", text=<redacted>]";
    }
}

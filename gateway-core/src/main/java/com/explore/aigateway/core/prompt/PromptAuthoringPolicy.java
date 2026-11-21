// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.prompt;

import com.explore.aigateway.core.tenant.TenantContext;

import java.util.Optional;

/**
 * Who may register which kind of change.
 * <p>
 * A prompt owner iterates on the user template, variables and settings freely. Changing the system
 * prompt, which carries the instructions the model weighs most heavily, needs a prompt admin.
 * Without that split, any owner could introduce unreviewed system-level instructions just by
 * registering a new version, and "reviewed" would mean nothing.
 * <p>
 * The first version of a prompt counts as a change if it has a system prompt at all. An owner can
 * still start a prompt alone, with an empty system prompt.
 */
public final class PromptAuthoringPolicy {

    public static final String ROLE_OWNER = "PROMPT_OWNER";
    public static final String ROLE_ADMIN = "PROMPT_ADMIN";

    private PromptAuthoringPolicy() {
    }

    public static boolean changesSystemPrompt(Optional<PromptVersion> latest, PromptDefinition candidate) {
        return latest
                .map(previous -> !previous.definition().systemPrompt().equals(candidate.systemPrompt()))
                .orElse(!candidate.systemPrompt().isEmpty());
    }

    public static boolean mayRegister(TenantContext caller, Optional<PromptVersion> latest,
                                      PromptDefinition candidate) {
        if (caller.hasRole(ROLE_ADMIN)) {
            return true;
        }
        return caller.hasRole(ROLE_OWNER) && !changesSystemPrompt(latest, candidate);
    }
}

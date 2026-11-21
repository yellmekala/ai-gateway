// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.prompt;

import com.explore.aigateway.core.hash.CanonicalDigest;
import com.explore.aigateway.core.invocation.GenerationSettings;
import com.explore.aigateway.core.invocation.RequestFingerprint;

import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import static com.explore.aigateway.core.prompt.PromptRuleViolation.Rule.INVALID_PROMPT_ID;
import static com.explore.aigateway.core.prompt.PromptRuleViolation.Rule.SYSTEM_PROMPT_NOT_TEMPLATABLE;
import static com.explore.aigateway.core.prompt.PromptRuleViolation.Rule.TEMPLATE_TOO_LONG;
import static com.explore.aigateway.core.prompt.PromptRuleViolation.Rule.UNDECLARED_VARIABLE;
import static com.explore.aigateway.core.prompt.PromptRuleViolation.Rule.UNUSED_VARIABLE;

/**
 * The content of one prompt version, checked when it is built.
 * <p>
 * The rules, all enforced here so no caller can skip them:
 * <ul>
 *   <li>the system prompt is static text. Caller variables flow into the user message only, so
 *       nothing a caller sends can become a system-level instruction;</li>
 *   <li>the user template parses under {@link PromptTemplate}'s substitution-only grammar;</li>
 *   <li>the variables the template uses and the variables the schema declares are the same set.
 *       A used-but-undeclared variable would bypass validation; a declared-but-unused one is dead
 *       weight that misleads reviewers about what the prompt reads.</li>
 * </ul>
 * {@code toString()} leaves the text out: prompt content does not belong in logs.
 */
public record PromptDefinition(String promptId,
                               String systemPrompt,
                               String userTemplate,
                               VariableSchema variables,
                               GenerationSettings settings) {

    public static final Pattern PROMPT_ID = Pattern.compile("[a-z0-9][a-z0-9._-]{0,127}");
    public static final int MAX_SYSTEM_PROMPT = 16_000;
    public static final int MAX_USER_TEMPLATE = 32_000;

    public PromptDefinition {
        if (promptId == null || !PROMPT_ID.matcher(promptId).matches()) {
            throw new PromptRuleViolation(INVALID_PROMPT_ID,
                    "promptId uses lowercase letters, digits, '.', '_' or '-' (at most 128 characters).");
        }
        systemPrompt = systemPrompt == null ? "" : systemPrompt;
        Objects.requireNonNull(userTemplate, "userTemplate");
        variables = variables == null ? VariableSchema.none() : variables;
        settings = settings == null ? GenerationSettings.DEFAULTS : settings;

        if (systemPrompt.length() > MAX_SYSTEM_PROMPT || userTemplate.length() > MAX_USER_TEMPLATE) {
            throw new PromptRuleViolation(TEMPLATE_TOO_LONG, "The system prompt is limited to " + MAX_SYSTEM_PROMPT
                    + " characters and the user template to " + MAX_USER_TEMPLATE + ".");
        }
        if (userTemplate.isBlank()) {
            throw new PromptRuleViolation(TEMPLATE_TOO_LONG, "The user template cannot be empty.");
        }
        if (systemPrompt.contains("{{")) {
            throw new PromptRuleViolation(SYSTEM_PROMPT_NOT_TEMPLATABLE,
                    "The system prompt cannot contain placeholders. Variables go in the user template only.");
        }

        Set<String> used = PromptTemplate.parse(userTemplate).variableNames();
        Set<String> declared = variables.names();
        Set<String> undeclared = new TreeSet<>(used);
        undeclared.removeAll(declared);
        if (!undeclared.isEmpty()) {
            throw new PromptRuleViolation(UNDECLARED_VARIABLE,
                    "The template uses variables that are not declared: " + undeclared + ".");
        }
        Set<String> unused = new TreeSet<>(declared);
        unused.removeAll(used);
        if (!unused.isEmpty()) {
            throw new PromptRuleViolation(UNUSED_VARIABLE,
                    "Declared variables are not used by the template: " + unused + ".");
        }
    }

    public PromptTemplate template() {
        return PromptTemplate.parse(userTemplate);
    }

    /**
     * Checksum over everything that changes what the model is asked: system prompt, template,
     * variable schema and generation settings. The schema is included because widening a length cap
     * or adding an enum value changes what the prompt can be made to say.
     */
    public String checksum() {
        CanonicalDigest digest = new CanonicalDigest()
                .field("prompt-content-v1")
                .field(promptId)
                .field(systemPrompt)
                .field(userTemplate)
                .field(variables.variables().size());
        for (VariableSpec spec : variables.variables()) {
            digest.field(spec.name())
                    .field(spec.type().name())
                    .field(spec.required())
                    .field(spec.maxLength() == null ? null : spec.maxLength().toString())
                    .field(spec.allowedValues().size());
            spec.allowedValues().forEach(digest::field);
        }
        RequestFingerprint.writeSettings(digest, settings);
        return digest.hex();
    }

    @Override
    public String toString() {
        return "PromptDefinition[promptId=" + promptId + ", variables=" + variables.names()
                + ", systemPrompt=<" + systemPrompt.length() + " chars>, userTemplate=<"
                + userTemplate.length() + " chars>]";
    }
}

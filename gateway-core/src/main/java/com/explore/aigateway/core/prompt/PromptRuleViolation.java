// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.prompt;

/**
 * A prompt, template or variable binding broke a registry rule.
 * <p>
 * Messages name the rule and, where useful, the variable or offset. They never include a submitted
 * value: a rejected variable value is caller data and may be a fragment of a customer prompt.
 */
public class PromptRuleViolation extends RuntimeException {

    public enum Rule {
        INVALID_PROMPT_ID,
        TEMPLATE_TOO_LONG,
        TEMPLATE_EXPRESSION_NOT_ALLOWED,
        TEMPLATE_UNTERMINATED_PLACEHOLDER,
        SYSTEM_PROMPT_NOT_TEMPLATABLE,
        UNDECLARED_VARIABLE,
        UNUSED_VARIABLE,
        INVALID_VARIABLE_SPEC,
        UNKNOWN_VARIABLE,
        MISSING_VARIABLE,
        INVALID_VARIABLE_VALUE
    }

    private final Rule rule;

    public PromptRuleViolation(Rule rule, String message) {
        super(message);
        this.rule = rule;
    }

    public Rule rule() {
        return rule;
    }
}

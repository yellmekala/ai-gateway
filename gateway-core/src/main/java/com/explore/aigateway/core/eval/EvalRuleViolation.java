// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.eval;

/**
 * An evaluation dataset, spec or run request broke a rule. Messages name the rule and the field.
 * They never include a submitted value: a dataset input is caller data.
 */
public class EvalRuleViolation extends RuntimeException {

    public enum Rule {
        INVALID_CASE,
        INVALID_ASSERTION,
        INVALID_DATASET,
        DATASET_NOT_SYNTHETIC,
        INVALID_POLICY
    }

    private final Rule rule;

    public EvalRuleViolation(Rule rule, String message) {
        super(message);
        this.rule = rule;
    }

    public Rule rule() {
        return rule;
    }
}

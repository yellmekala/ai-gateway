// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.prompt;

import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * One declared template variable.
 * <p>
 * Every string variable has a length cap, with a default when none is declared. An uncapped
 * variable lets one caller push a whole document through a template that was reviewed with a short
 * name in mind, and the cost estimate made at review time stops meaning anything.
 */
public record VariableSpec(String name, VariableType type, boolean required, Integer maxLength,
                           List<String> allowedValues) {

    public static final int DEFAULT_MAX_LENGTH = 2_000;
    public static final int MAX_LENGTH_CEILING = 32_000;

    static final Pattern NAME = Pattern.compile("[a-z][A-Za-z0-9_]{0,63}");

    public VariableSpec {
        if (name == null || !NAME.matcher(name).matches()) {
            throw invalid("Variable names start with a lowercase letter and use letters, digits or '_' "
                    + "(at most 64 characters).");
        }
        Objects.requireNonNull(type, "type");
        allowedValues = allowedValues == null ? List.of() : List.copyOf(allowedValues);

        switch (type) {
            case STRING -> {
                maxLength = maxLength == null ? DEFAULT_MAX_LENGTH : maxLength;
                if (maxLength < 1 || maxLength > MAX_LENGTH_CEILING) {
                    throw invalid("maxLength for '" + name + "' must be between 1 and " + MAX_LENGTH_CEILING + ".");
                }
                requireNoAllowedValues(name, allowedValues);
            }
            case INTEGER -> {
                if (maxLength != null) {
                    throw invalid("maxLength applies to STRING variables only ('" + name + "').");
                }
                requireNoAllowedValues(name, allowedValues);
            }
            case ENUM -> {
                if (maxLength != null) {
                    throw invalid("maxLength applies to STRING variables only ('" + name + "').");
                }
                if (allowedValues.isEmpty() || allowedValues.size() > 50) {
                    throw invalid("ENUM variable '" + name + "' needs between 1 and 50 allowed values.");
                }
                if (allowedValues.stream().distinct().count() != allowedValues.size()
                        || allowedValues.stream().anyMatch(v -> v == null || v.isBlank() || v.length() > 64)) {
                    throw invalid("Allowed values for '" + name + "' must be distinct, non-blank and at most "
                            + "64 characters.");
                }
            }
        }
    }

    public static VariableSpec string(String name, boolean required, Integer maxLength) {
        return new VariableSpec(name, VariableType.STRING, required, maxLength, List.of());
    }

    private static void requireNoAllowedValues(String name, List<String> allowedValues) {
        if (!allowedValues.isEmpty()) {
            throw invalid("allowedValues applies to ENUM variables only ('" + name + "').");
        }
    }

    private static PromptRuleViolation invalid(String message) {
        return new PromptRuleViolation(PromptRuleViolation.Rule.INVALID_VARIABLE_SPEC, message);
    }
}

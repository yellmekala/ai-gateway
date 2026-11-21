// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.prompt;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static com.explore.aigateway.core.prompt.PromptRuleViolation.Rule.INVALID_VARIABLE_SPEC;
import static com.explore.aigateway.core.prompt.PromptRuleViolation.Rule.INVALID_VARIABLE_VALUE;
import static com.explore.aigateway.core.prompt.PromptRuleViolation.Rule.MISSING_VARIABLE;
import static com.explore.aigateway.core.prompt.PromptRuleViolation.Rule.UNKNOWN_VARIABLE;

/**
 * The declared variables of one prompt version, and the check that a caller's bindings match them.
 * <p>
 * Specs are kept sorted by name so the checksum does not depend on the order an author happened to
 * list them in.
 */
public record VariableSchema(List<VariableSpec> variables) {

    private static final int MAX_VARIABLES = 32;
    private static final Pattern INTEGER = Pattern.compile("-?\\d{1,18}");

    public VariableSchema {
        variables = variables == null ? List.of()
                : variables.stream().sorted(Comparator.comparing(VariableSpec::name)).toList();
        if (variables.size() > MAX_VARIABLES) {
            throw new PromptRuleViolation(INVALID_VARIABLE_SPEC,
                    "A prompt can declare at most " + MAX_VARIABLES + " variables.");
        }
        Set<String> names = variables.stream().map(VariableSpec::name).collect(Collectors.toSet());
        if (names.size() != variables.size()) {
            throw new PromptRuleViolation(INVALID_VARIABLE_SPEC, "Variable names must be unique.");
        }
    }

    public static VariableSchema none() {
        return new VariableSchema(List.of());
    }

    public Set<String> names() {
        return variables.stream().map(VariableSpec::name).collect(Collectors.toUnmodifiableSet());
    }

    public Optional<VariableSpec> find(String name) {
        return variables.stream().filter(v -> v.name().equals(name)).findFirst();
    }

    /**
     * Checks the caller's bindings and returns the value to substitute for every declared variable.
     * An optional variable left out becomes an empty string, so rendering never meets a gap.
     */
    public Map<String, String> bind(Map<String, String> bindings) {
        Map<String, String> supplied = bindings == null ? Map.of() : bindings;

        // Sorted, so the first error reported is the same on every run.
        for (String name : new TreeMap<>(supplied).keySet()) {
            if (find(name).isEmpty()) {
                // The name is echoed only when it is shaped like a variable name; anything else could
                // be arbitrary caller text.
                String shown = name != null && VariableSpec.NAME.matcher(name).matches() ? "'" + name + "'" : "a variable";
                throw new PromptRuleViolation(UNKNOWN_VARIABLE,
                        "This prompt does not declare " + shown + ". Unknown variables are rejected, not ignored.");
            }
        }

        Map<String, String> bound = new HashMap<>();
        for (VariableSpec spec : variables) {
            String value = supplied.get(spec.name());
            if (value == null) {
                if (spec.required()) {
                    throw new PromptRuleViolation(MISSING_VARIABLE, "Variable '" + spec.name() + "' is required.");
                }
                bound.put(spec.name(), "");
                continue;
            }
            check(spec, value);
            bound.put(spec.name(), value);
        }
        return Map.copyOf(bound);
    }

    private static void check(VariableSpec spec, String value) {
        switch (spec.type()) {
            case STRING -> {
                if (value.codePointCount(0, value.length()) > spec.maxLength()) {
                    throw new PromptRuleViolation(INVALID_VARIABLE_VALUE,
                            "Variable '" + spec.name() + "' is longer than " + spec.maxLength() + " characters.");
                }
            }
            case INTEGER -> {
                if (!INTEGER.matcher(value).matches()) {
                    throw new PromptRuleViolation(INVALID_VARIABLE_VALUE,
                            "Variable '" + spec.name() + "' must be a whole number.");
                }
            }
            case ENUM -> {
                if (!spec.allowedValues().contains(value)) {
                    throw new PromptRuleViolation(INVALID_VARIABLE_VALUE,
                            "Variable '" + spec.name() + "' must be one of its declared values.");
                }
            }
        }
    }
}

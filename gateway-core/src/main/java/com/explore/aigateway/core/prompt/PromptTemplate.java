// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.prompt;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

import static com.explore.aigateway.core.prompt.PromptRuleViolation.Rule.TEMPLATE_EXPRESSION_NOT_ALLOWED;
import static com.explore.aigateway.core.prompt.PromptRuleViolation.Rule.TEMPLATE_UNTERMINATED_PLACEHOLDER;

/**
 * A parsed user template: literal text and {@code {{name}}} slots, nothing else.
 * <p>
 * This is a substitution engine on purpose, not a template language. There are no expressions,
 * filters, conditionals, loops, property paths or includes, and no general-purpose engine sits
 * underneath. A registry backed by an expression language turns every prompt author into someone who
 * can run code in the gateway; that is not a risk worth carrying to save a few string joins.
 * <p>
 * Anything between a pair of double braces that is not a bare variable name is rejected when the
 * version is registered, so a bad template fails in review rather than at call time. Rendering is a
 * single pass: a value containing {@code {{other}}} is inserted as those literal characters and never
 * expanded, which is what stops a caller from reaching variables through their own input.
 */
public final class PromptTemplate {

    private static final Pattern SLOT_NAME = VariableSpec.NAME;

    private sealed interface Segment permits Literal, Slot {
    }

    private record Literal(String text) implements Segment {
    }

    private record Slot(String name) implements Segment {
    }

    private final List<Segment> segments;
    private final Set<String> variableNames;

    private PromptTemplate(List<Segment> segments) {
        this.segments = List.copyOf(segments);
        Set<String> names = new LinkedHashSet<>();
        for (Segment segment : segments) {
            if (segment instanceof Slot slot) {
                names.add(slot.name());
            }
        }
        this.variableNames = Collections.unmodifiableSet(names);
    }

    public static PromptTemplate parse(String source) {
        Objects.requireNonNull(source, "source");
        List<Segment> segments = new ArrayList<>();
        StringBuilder literal = new StringBuilder();
        int index = 0;
        while (index < source.length()) {
            int open = source.indexOf("{{", index);
            if (open < 0) {
                literal.append(source, index, source.length());
                break;
            }
            literal.append(source, index, open);
            int close = source.indexOf("}}", open + 2);
            if (close < 0) {
                throw new PromptRuleViolation(TEMPLATE_UNTERMINATED_PLACEHOLDER,
                        "The '{{' at offset " + open + " is never closed.");
            }
            String inner = source.substring(open + 2, close);
            if (!SLOT_NAME.matcher(inner).matches()) {
                // Offset only: the template is the author's text and does not need repeating back.
                throw new PromptRuleViolation(TEMPLATE_EXPRESSION_NOT_ALLOWED,
                        "The placeholder at offset " + open + " is not a plain variable name. Templates "
                                + "support {{name}} substitution only: no expressions, filters, paths or spaces.");
            }
            if (!literal.isEmpty()) {
                segments.add(new Literal(literal.toString()));
                literal.setLength(0);
            }
            segments.add(new Slot(inner));
            index = close + 2;
        }
        if (!literal.isEmpty()) {
            segments.add(new Literal(literal.toString()));
        }
        return new PromptTemplate(segments);
    }

    /** Variable names in order of first use. */
    public Set<String> variableNames() {
        return variableNames;
    }

    /**
     * Substitutes already-validated values. Callers go through {@link VariableSchema#bind} first;
     * a slot with no value here is a programming error, not a caller error.
     */
    public String render(Map<String, String> values) {
        StringBuilder out = new StringBuilder();
        for (Segment segment : segments) {
            switch (segment) {
                case Literal literal -> out.append(literal.text());
                case Slot slot -> {
                    String value = values.get(slot.name());
                    if (value == null) {
                        throw new IllegalStateException("No bound value for slot " + slot.name());
                    }
                    out.append(value);
                }
            }
        }
        return out.toString();
    }
}

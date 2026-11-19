// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.outbox;

import java.util.regex.Pattern;

/**
 * What a published payload field may hold. There is deliberately no kind for text: a field that could carry a
 * sentence has nowhere to be declared, so it cannot be published (ADR-8).
 * <p>
 * {@link #IDENTIFIER} is the loosest kind and still has no room for prose: no whitespace, bounded length, a
 * small character set. A model key, a prompt id, a region, a pricing version and a subject fit it; a prompt does not.
 */
public enum EventFieldKind {

    /** A UUID in its canonical string form. */
    UUID_STRING(Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")),
    /** An enum constant name: upper snake case. */
    ENUM_NAME(Pattern.compile("[A-Z][A-Z0-9_]{0,63}")),
    /** A key, id or version: no whitespace, at most 128 characters. */
    IDENTIFIER(Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:/@-]{0,127}")),
    /** A SHA-256 digest in lower-case hex. */
    SHA256_HEX(Pattern.compile("[0-9a-f]{64}")),
    /** Money or a percentage as a plain decimal string, never a JSON number (no doubles for money). */
    DECIMAL_STRING(Pattern.compile("-?[0-9]{1,18}(\\.[0-9]{1,8})?")),
    /** A whole number. */
    INTEGER(null),
    /** true or false. */
    BOOLEAN(null);

    private final Pattern pattern;

    EventFieldKind(Pattern pattern) {
        this.pattern = pattern;
    }

    public boolean accepts(Object value) {
        return switch (this) {
            case INTEGER -> value instanceof Integer || value instanceof Long || value instanceof Short;
            case BOOLEAN -> value instanceof Boolean;
            default -> value instanceof String s && pattern.matcher(s).matches();
        };
    }
}

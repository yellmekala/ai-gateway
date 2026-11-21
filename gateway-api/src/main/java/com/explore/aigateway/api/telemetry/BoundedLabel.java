// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.telemetry;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * One metric label whose values come from configuration or code rather than from an enum: a model key from the
 * catalogue, an error code. The first {@code max} distinct values that match the shape are reported as themselves;
 * anything else, and anything after that, is reported as {@value #OTHER}. The label's cardinality is therefore at
 * most {@code max + 1} by construction, whatever the catalogue grows to or a future code path passes in, and a value
 * that does not look like an identifier never reaches a metric at all.
 */
final class BoundedLabel {

    static final String OTHER = "other";

    private final int max;
    private final Pattern shape;
    private final Set<String> admitted = ConcurrentHashMap.newKeySet();

    BoundedLabel(int max, Pattern shape) {
        if (max < 1) {
            throw new IllegalArgumentException("max must be positive");
        }
        this.max = max;
        this.shape = shape;
    }

    String valueOf(String raw) {
        if (raw == null || !shape.matcher(raw).matches()) {
            return OTHER;
        }
        if (admitted.contains(raw)) {
            return raw;
        }
        synchronized (this) {
            if (admitted.contains(raw)) {
                return raw;
            }
            if (admitted.size() < max) {
                admitted.add(raw);
                return raw;
            }
        }
        return OTHER;
    }

    int max() {
        return max;
    }
}

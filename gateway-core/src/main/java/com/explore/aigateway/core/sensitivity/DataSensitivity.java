// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.sensitivity;

/**
 * How sensitive a request is, as far as the pattern detectors can tell (ADR-20). Ordered: a model cleared for a
 * level is cleared for every level below it. The declaration order is the ordering, so do not reorder.
 */
public enum DataSensitivity {
    PUBLIC,
    INTERNAL,
    RESTRICTED;

    /** True when something cleared for {@code this} may receive data of level {@code level}. */
    public boolean clears(DataSensitivity level) {
        return compareTo(level) >= 0;
    }

    public static DataSensitivity max(DataSensitivity a, DataSensitivity b) {
        return a.compareTo(b) >= 0 ? a : b;
    }
}

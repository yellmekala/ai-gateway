// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.aggregator.event;

/**
 * An event that can never be processed as it stands: unparseable, incompatible, or contradicting its own key.
 * Retrying cannot help, so it goes to the dead-letter topic at once (EVENTS.md section 9).
 * <p>
 * {@code code} names the problem and the field, never the value: a poison record is, by definition, one we did not
 * expect, so its contents are the last thing to put in a log line.
 */
public final class PoisonEventException extends RuntimeException {

    private final String code;

    public PoisonEventException(String code) {
        super(code, null, false, false);
        this.code = code;
    }

    public String code() {
        return code;
    }
}

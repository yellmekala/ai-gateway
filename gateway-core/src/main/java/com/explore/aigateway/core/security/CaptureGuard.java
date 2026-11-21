// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.security;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * The gate in front of debug capture of prompt and response text. Capture is the one feature that
 * breaks the no-payload rule on purpose, so enabling it demands every control at once, and the
 * process refuses to start otherwise: a misconfiguration is found at deploy time, not in an incident.
 * <p>
 * Required together: an approved environment, synthetic data only, an encryption key, a short
 * retention, and access auditing. When capture is off, nothing else is checked.
 * <p>
 * This is the gate only. No capture writer exists yet; the guard is what any future one must pass.
 */
public final class CaptureGuard {

    public static final Duration MAX_RETENTION = Duration.ofHours(24);

    public record Settings(boolean enabled, Set<String> approvedProfiles, boolean syntheticDataOnly,
                           boolean encryptionKeyPresent, Duration retention, boolean accessAudit) {

        public Settings {
            approvedProfiles = approvedProfiles == null ? Set.of() : Set.copyOf(approvedProfiles);
        }
    }

    private CaptureGuard() {
    }

    /** Throws with every violated control named, so one failed start tells the operator everything. */
    public static void requireSafe(Settings settings, Set<String> activeProfiles) {
        if (!settings.enabled()) {
            return;
        }
        List<String> violations = new ArrayList<>();
        boolean approved = activeProfiles.stream().anyMatch(settings.approvedProfiles()::contains);
        if (!approved) {
            violations.add("no active profile is in gateway.debug-capture.approved-profiles "
                    + settings.approvedProfiles());
        }
        if (!settings.syntheticDataOnly()) {
            violations.add("gateway.debug-capture.synthetic-data-only must be true");
        }
        if (!settings.encryptionKeyPresent()) {
            violations.add("gateway.debug-capture.encryption-key is missing");
        }
        if (settings.retention() == null || settings.retention().isNegative() || settings.retention().isZero()
                || settings.retention().compareTo(MAX_RETENTION) > 0) {
            violations.add("gateway.debug-capture.retention must be between 1 second and " + MAX_RETENTION);
        }
        if (!settings.accessAudit()) {
            violations.add("gateway.debug-capture.access-audit must be true");
        }
        if (!violations.isEmpty()) {
            throw new IllegalStateException("Debug capture is enabled without its controls; refusing to start: "
                    + String.join("; ", violations));
        }
    }
}

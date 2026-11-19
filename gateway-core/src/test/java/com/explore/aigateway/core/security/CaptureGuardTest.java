// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * RELEASE-BLOCKING (plan 5.5). Debug capture of prompt text is the one place the no-payload rule is
 * broken on purpose, so it is off by default and, when on, demands every control or the process
 * refuses to start. The guard is the gate; no capture writer exists yet.
 */
@DisplayName("Debug capture guard (plan 5.5, release-blocking)")
class CaptureGuardTest {

    private static final Set<String> APPROVED = Set.of("local", "it");

    private static CaptureGuard.Settings on(boolean synthetic, boolean key, Duration retention, boolean audit) {
        return new CaptureGuard.Settings(true, APPROVED, synthetic, key, retention, audit);
    }

    @Test
    @DisplayName("off by default: nothing is checked, nothing can fail")
    void offIsAlwaysFine() {
        CaptureGuard.Settings off = new CaptureGuard.Settings(false, Set.of(), false, false, null, false);
        assertDoesNotThrow(() -> CaptureGuard.requireSafe(off, Set.of("production")));
    }

    @Test
    @DisplayName("on, in an approved environment, with every control: allowed")
    void fullyControlledIsAllowed() {
        assertDoesNotThrow(() -> CaptureGuard.requireSafe(on(true, true, Duration.ofHours(1), true), Set.of("local")));
    }

    @Test
    @DisplayName("on outside an approved environment: the process refuses to start")
    void refusedOutsideApprovedEnvironments() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> CaptureGuard.requireSafe(on(true, true, Duration.ofHours(1), true), Set.of("production")));
        assertTrue(e.getMessage().contains("approved-profiles"));
    }

    @Test
    @DisplayName("no active profile at all is not an approved environment")
    void noProfileIsNotApproved() {
        assertThrows(IllegalStateException.class,
                () -> CaptureGuard.requireSafe(on(true, true, Duration.ofHours(1), true), Set.of()));
    }

    @Test
    @DisplayName("each missing control is refused on its own")
    void eachControlIsRequired() {
        Set<String> profiles = Set.of("local");
        assertTrue(message(on(false, true, Duration.ofHours(1), true), profiles).contains("synthetic-data-only"));
        assertTrue(message(on(true, false, Duration.ofHours(1), true), profiles).contains("encryption-key"));
        assertTrue(message(on(true, true, Duration.ofHours(1), false), profiles).contains("access-audit"));
        assertTrue(message(on(true, true, null, true), profiles).contains("retention"));
        assertTrue(message(on(true, true, Duration.ZERO, true), profiles).contains("retention"));
        assertTrue(message(on(true, true, Duration.ofDays(7), true), profiles).contains("retention"));
    }

    @Test
    @DisplayName("every violation is reported at once, so one failed start says everything")
    void allViolationsAreNamedTogether() {
        String message = message(on(false, false, Duration.ofDays(30), false), Set.of("production"));
        for (String part : new String[]{"approved-profiles", "synthetic-data-only", "encryption-key", "retention",
                "access-audit"}) {
            assertTrue(message.contains(part), "missing from the message: " + part);
        }
    }

    private static String message(CaptureGuard.Settings settings, Set<String> profiles) {
        return assertThrows(IllegalStateException.class, () -> CaptureGuard.requireSafe(settings, profiles))
                .getMessage();
    }
}

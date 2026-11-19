// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.outbox;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Plan 8.1: the durable publish marker comes before retention, and the replay window after it. */
@DisplayName("Outbox retention")
class OutboxRetentionTest {

    private static final Instant NOW = Instant.parse("2026-11-20T12:00:00Z");
    private final OutboxRetention retention = new OutboxRetention(Duration.ofDays(7));

    @Test
    @DisplayName("an unpublished row is never deletable, however old")
    void unpublishedNeverDeletable() {
        assertFalse(retention.deletable(null, NOW));
        assertFalse(retention.deletable(null, NOW.plus(Duration.ofDays(3650))));
    }

    @Test
    @DisplayName("a published row is kept for the replay window after publication")
    void keptForTheReplayWindow() {
        assertFalse(retention.deletable(NOW.minus(Duration.ofDays(1)), NOW), "published yesterday");
        assertFalse(retention.deletable(NOW.minus(Duration.ofDays(7)), NOW), "exactly at the window: kept");
        assertTrue(retention.deletable(NOW.minus(Duration.ofDays(7)).minusSeconds(1), NOW));
        assertEquals(Instant.parse("2026-11-13T12:00:00Z"), retention.cutoff(NOW));
    }

    @Test
    @DisplayName("a replay window shorter than a day is refused at construction")
    void tooShortRefused() {
        assertThrows(IllegalArgumentException.class, () -> new OutboxRetention(Duration.ofHours(1)));
        assertThrows(IllegalArgumentException.class, () -> new OutboxRetention(Duration.ZERO));
    }
}
